package com.pigeontechies.pst;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

public final class PstWebSecurity {

    private PstWebSecurity() {}

    public static JSONObject enumerateSubdomains(String domain)
            throws Exception {

        domain = domain.toLowerCase(Locale.US).trim();

        if (!domain.matches(
                "(?i)(?=.{1,253}$)[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?\\.[a-z]{2,63}"
        )) {
            throw new IllegalArgumentException("Invalid domain name.");
        }

        JSONObject report = new JSONObject();
        JSONArray subdomains = new JSONArray();
        Set<String> discovered = new LinkedHashSet<>();

        String query = URLEncoder.encode(
                "%." + domain, "UTF-8"
        );

        HttpURLConnection connection = null;

        try {
            URL url = new URL(
                    "https://crt.sh/?q=" + query + "&output=json"
            );

            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(15000);
            connection.setRequestProperty(
                    "User-Agent", "Pigeon-Security-Toolkit/1.0"
            );

            int responseCode = connection.getResponseCode();

            if (responseCode != 200) {
                throw new Exception(
                        "Certificate Transparency service returned HTTP "
                                + responseCode
                );
            }

            StringBuilder body = new StringBuilder();

            try (InputStream stream = connection.getInputStream();
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(
                                 stream, StandardCharsets.UTF_8
                         ))) {

                String line;
                int total = 0;

                while ((line = reader.readLine()) != null) {
                    total += line.length();

                    if (total > 2000000) {
                        throw new Exception(
                                "Certificate Transparency response too large."
                        );
                    }

                    body.append(line);
                }
            }

            JSONArray records = new JSONArray(body.toString());

            for (int i = 0; i < records.length(); i++) {

                JSONObject record = records.optJSONObject(i);

                if (record == null) continue;

                String names = record.optString(
                        "name_value", ""
                );

                for (String candidate : names.split("\\n")) {

                    String hostname = candidate.trim()
                            .toLowerCase(Locale.US);

                    if (hostname.startsWith("*.")) {
                        hostname = hostname.substring(2);
                    }

                    if (hostname.isEmpty()
                            || hostname.length() > 253
                            || !hostname.matches(
                            "(?i)[a-z0-9.-]+\\.[a-z]{2,63}"
                    )) {
                        continue;
                    }

                    if (hostname.equals(domain)
                            || hostname.endsWith("." + domain)) {
                        discovered.add(hostname);
                    }

                    if (discovered.size() >= 100) break;
                }

                if (discovered.size() >= 100) break;
            }

            int cnameChecks = 0;

            for (String hostname : discovered) {

                JSONObject item = new JSONObject();
                item.put("hostname", hostname);

                try {
                    InetAddress[] addresses =
                            InetAddress.getAllByName(hostname);

                    JSONArray ips = new JSONArray();

                    for (InetAddress address : addresses) {
                        ips.put(address.getHostAddress());
                    }

                    item.put("dns_status", "RESOLVES");
                    item.put("addresses", ips);

                } catch (Exception e) {
                    item.put("dns_status", "DOES_NOT_RESOLVE");
                    item.put("addresses", new JSONArray());
                    item.put(
                            "note",
                            "Possible stale DNS record; not proof of takeover."
                    );
                }

                if (cnameChecks < 20) {
                    item.put("takeover_assessment", inspectCnameRisk(hostname));
                    cnameChecks++;
                } else {
                    JSONObject skipped = new JSONObject();
                    skipped.put("risk", "NOT_CHECKED_LIMIT");
                    skipped.put("severity", "UNKNOWN");
                    skipped.put(
                            "evidence",
                            "Detailed CNAME assessment limit reached. This subdomain was not checked."
                    );
                    item.put("takeover_assessment", skipped);
                }

                subdomains.put(item);
            }

            report.put("tool", "Pigeon Security Toolkit");
            report.put("scan_type", "Subdomain Discovery");
            report.put("target", domain);
            report.put("source", "Certificate Transparency");
            report.put("records_found", subdomains.length());
            report.put("subdomains", subdomains);
            report.put(
                    "notice",
                    "Certificate records are historical evidence. "
                            + "DNS resolution does not establish service ownership "
                            + "or prove a subdomain takeover vulnerability."
            );

            report.put(
                    "finished_at",
                    new java.text.SimpleDateFormat(
                            "yyyy-MM-dd HH:mm:ss",
                            java.util.Locale.US
                    ).format(new java.util.Date())
            );

            return report;

        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }


    // Passive CNAME assessment. This does not attempt to claim or exploit services.
    private static JSONObject inspectCnameRisk(String hostname) {
        JSONObject result = new JSONObject();

        try {
            JSONObject cnameResponse = queryDns(hostname, "CNAME");
            JSONArray answers = cnameResponse.optJSONArray("Answer");
            JSONArray targets = new JSONArray();
            Set<String> uniqueTargets = new LinkedHashSet<>();

            if (answers != null) {
                for (int i = 0; i < answers.length(); i++) {
                    JSONObject answer = answers.optJSONObject(i);
                    if (answer == null || answer.optInt("type") != 5) continue;

                    String target = answer.optString("data", "")
                            .trim().toLowerCase(Locale.US);

                    if (target.endsWith(".")) {
                        target = target.substring(0, target.length() - 1);
                    }

                    if (!target.isEmpty() && uniqueTargets.add(target)) {
                        targets.put(target);
                    }
                }
            }

            result.put("cname_targets", targets);

            if (targets.length() == 0) {
                result.put("risk", "NOT_DETECTED");
                result.put("severity", "INFO");
                result.put("evidence", "No CNAME record returned.");
                return result;
            }

            boolean possibleDangling = false;
            JSONArray checks = new JSONArray();

            int targetChecks = Math.min(targets.length(), 3);

            for (int i = 0; i < targetChecks; i++) {
                String target = targets.optString(i);

                JSONObject a = queryDns(target, "A");
                JSONObject aaaa = queryDns(target, "AAAA");

                int aStatus = a.optInt("Status", -1);
                int aaaaStatus = aaaa.optInt("Status", -1);

                JSONObject check = new JSONObject();
                check.put("target", target);
                check.put("a_dns_status", aStatus);
                check.put("aaaa_dns_status", aaaaStatus);
                checks.put(check);

                if (aStatus == 3 && aaaaStatus == 3) {
                    possibleDangling = true;
                }
            }

            result.put("target_checks", checks);

            if (targets.length() > targetChecks) {
                result.put(
                        "target_check_notice",
                        "Only the first three CNAME targets were assessed."
                );
            }

            if (possibleDangling) {
                result.put("risk", "POTENTIAL_DANGLING_CNAME");
                result.put("severity", "MEDIUM");
                result.put(
                    "evidence",
                    "A CNAME destination returned NXDOMAIN for both A and AAAA queries."
                );
                result.put(
                    "recommendation",
                    "Verify the DNS destination and remove or correct abandoned CNAME records."
                );
            } else {
                result.put("risk", "NO_DANGLING_CNAME_INDICATOR");
                result.put("severity", "INFO");
                result.put(
                    "evidence",
                    "The CNAME destination did not return NXDOMAIN for both address checks."
                );
            }

        } catch (Exception e) {
            try {
                result.put("risk", "ASSESSMENT_INCOMPLETE");
                result.put("severity", "UNKNOWN");
                result.put("evidence", e.getMessage());
            } catch (Exception ignored) {}
        }

        return result;
    }

    private static JSONObject queryDns(String hostname, String type)
            throws Exception {

        String query = URLEncoder.encode(hostname, "UTF-8");
        URL url = new URL(
            "https://cloudflare-dns.com/dns-query?name="
                + query + "&type=" + type
        );

        HttpURLConnection connection =
                (HttpURLConnection) url.openConnection();

        connection.setRequestMethod("GET");
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(10000);
        connection.setRequestProperty(
                "Accept", "application/dns-json"
        );
        connection.setRequestProperty(
                "User-Agent", "Pigeon-Security-Toolkit/1.0"
        );

        try {
            int code = connection.getResponseCode();

            if (code != 200) {
                throw new Exception("DNS-over-HTTPS returned HTTP " + code);
            }

            StringBuilder body = new StringBuilder();

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(
                            connection.getInputStream(),
                            StandardCharsets.UTF_8))) {

                String line;
                while ((line = reader.readLine()) != null) {
                    body.append(line);
                    if (body.length() > 256000) {
                        throw new Exception("DNS response too large.");
                    }
                }
            }

            return new JSONObject(body.toString());

        } finally {
            connection.disconnect();
        }
    }


    public static JSONObject testXssReflection(String targetUrl) throws Exception {
        URL original = new URL(targetUrl.trim());

        if (!original.getProtocol().equalsIgnoreCase("http")
                && !original.getProtocol().equalsIgnoreCase("https")) {
            throw new IllegalArgumentException("Only HTTP and HTTPS are supported.");
        }

        if (original.getHost().isEmpty() || original.getUserInfo() != null) {
            throw new IllegalArgumentException("Invalid target URL.");
        }

        String query = original.getQuery();
        if (query == null || query.isEmpty()) {
            throw new IllegalArgumentException("URL must contain query parameters.");
        }

        String base = targetUrl.trim();
        int hash = base.indexOf('#');
        if (hash >= 0) base = base.substring(0, hash);
        int q = base.indexOf('?');
        base = base.substring(0, q);

        String[] params = query.split("&");
        JSONArray findings = new JSONArray();
        int tested = 0;
        int reflected = 0;

        for (int i = 0; i < params.length && tested < 10; i++) {
            if (params[i].isEmpty()) continue;

            int eq = params[i].indexOf('=');
            String name = eq >= 0 ? params[i].substring(0, eq) : params[i];
            String marker = "PSTXSS" +
                    java.util.UUID.randomUUID().toString().replace("-", "");

            StringBuilder changed = new StringBuilder();
            for (int j = 0; j < params.length; j++) {
                if (j > 0) changed.append("&");
                if (j == i) changed.append(name).append("=").append(marker);
                else changed.append(params[j]);
            }
            HttpURLConnection c = (HttpURLConnection)
                    new URL(base + "?" + changed).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Pigeon-Security-Toolkit/1.0");

            JSONObject item = new JSONObject();
            item.put("parameter", name);

            try {
                int status = c.getResponseCode();
                InputStream stream = status >= 400
                        ? c.getErrorStream() : c.getInputStream();

                StringBuilder body = new StringBuilder();
                if (stream != null) {
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null &&
                                body.length() < 524288) {
                            body.append(line).append('\n');
                        }
                    }
                }

                item.put("http_status", status);

                if (body.indexOf(marker) >= 0) {
                    reflected++;
                    item.put("result", "REFLECTED_MARKER");
                    item.put("severity", "INFO");
                    item.put("evidence", "Inert marker appeared in response.");
                } else {
                    item.put("result", "NO_REFLECTION");
                    item.put("severity", "INFO");
                }
            } finally {
                c.disconnect();
            }

            findings.put(item);
            tested++;
        }        JSONObject report = new JSONObject();
        report.put("tool", "Pigeon Security Toolkit");
        report.put("scan_type", "Safe XSS Reflection Check");
        report.put("target", targetUrl);
        report.put("parameters_tested", tested);
        report.put("reflected_parameters", reflected);
        report.put("findings", findings);
        report.put("notice",
                "Inert markers only. No scripts executed. "
                + "Reflection alone does not prove XSS.");
        report.put("finished_at", new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", Locale.US
        ).format(new java.util.Date()));

        return report;
    }

}

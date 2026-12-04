package com.unifiedsupportinbox.provider.email.internal;

import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.InitialDirContext;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Suggests mailbox settings from the address the administrator typed (DEC-ONBOARDING-WIZARD-001, P2 #35).
 * Well-known consumer domains are matched directly; a company domain is resolved through its public MX records,
 * so a Google Workspace or Zoho domain gets the right preset. Only the domain is looked up; nothing is stored.
 */
@RestController
@RequestMapping("/api/v1/admin/integrations/email")
class EmailProviderDetector {

    private static final Pattern DOMAIN = Pattern.compile("(?=.{1,253}$)([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}");
    private static final Map<String, String> KNOWN = Map.ofEntries(
            Map.entry("gmail.com", "gmail"), Map.entry("googlemail.com", "gmail"),
            Map.entry("icloud.com", "icloud"), Map.entry("me.com", "icloud"), Map.entry("mac.com", "icloud"),
            Map.entry("yahoo.com", "yahoo"),
            Map.entry("onet.pl", "onet"), Map.entry("op.pl", "onet"), Map.entry("vp.pl", "onet"), Map.entry("onet.eu", "onet"),
            Map.entry("wp.pl", "wp"),
            Map.entry("interia.pl", "interia"), Map.entry("interia.eu", "interia"), Map.entry("poczta.fm", "interia"),
            Map.entry("o2.pl", "o2"), Map.entry("tlen.pl", "o2"),
            Map.entry("zoho.com", "zoho"), Map.entry("zohomail.eu", "zoho"),
            Map.entry("outlook.com", "microsoft"), Map.entry("hotmail.com", "microsoft"), Map.entry("live.com", "microsoft"));

    /** Port for the DNS lookup so tests never touch the network. */
    interface MxLookup {
        List<String> exchangers(String domain);
    }

    private final MxLookup mx;

    EmailProviderDetector(MxLookup mx) {
        this.mx = mx;
    }

    record Detection(String preset) { }

    @GetMapping("/detect")
    ResponseEntity<Detection> detect(@RequestParam(required = false) String address) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Detection(presetFor(address)));
    }

    String presetFor(String address) {
        if (address == null) return "custom";
        int at = address.lastIndexOf('@');
        String domain = (at < 0 ? address : address.substring(at + 1)).trim().toLowerCase(Locale.ROOT);
        if (!DOMAIN.matcher(domain).matches()) return "custom";
        String known = KNOWN.get(domain);
        if (known != null) return known;
        for (String exchanger : mx.exchangers(domain)) {
            String host = exchanger.toLowerCase(Locale.ROOT);
            if (host.endsWith(".google.com") || host.endsWith(".googlemail.com")) return "gmail";
            if (host.contains(".zoho.")) return "zoho";
            if (host.endsWith(".protection.outlook.com") || host.endsWith(".outlook.com")) return "microsoft";
        }
        return "custom";
    }

    @Component
    static class DnsMxLookup implements MxLookup {
        @Override
        public List<String> exchangers(String domain) {
            Hashtable<String, String> environment = new Hashtable<>();
            environment.put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory");
            environment.put("com.sun.jndi.dns.timeout.initial", "1500");
            environment.put("com.sun.jndi.dns.timeout.retries", "1");
            List<String> result = new ArrayList<>();
            try {
                var context = new InitialDirContext(environment);
                try {
                    Attribute records = context.getAttributes(domain, new String[] {"MX"}).get("MX");
                    if (records == null) return result;
                    for (int index = 0; index < records.size() && index < 10; index++) {
                        String[] parts = String.valueOf(records.get(index)).trim().split("\\s+");
                        String host = parts[parts.length - 1];
                        result.add(host.endsWith(".") ? host.substring(0, host.length() - 1) : host);
                    }
                } finally {
                    context.close();
                }
            } catch (NamingException | RuntimeException unavailable) {
                // No MX answer: the administrator picks the provider manually.
            }
            return result;
        }
    }
}

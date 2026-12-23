package com.ultron.nexus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Security Shield ported from OpenUltron's CredentialStripper, InjectionScanner & ultron-security.
 */
public final class SecurityShield {

    private static final String[][] SECRET_PATTERNS = {
        {"private_key", "-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----"},
        {"jwt_token", "\\beyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\b"},
        {"openai_or_api_key", "\\bsk-[a-zA-Z0-9_-]{20,}"},
        {"gemini_api_key", "\\bAIza[0-9A-Za-z\\-_]{35}\\b"},
        {"nvidia_api_key", "\\bnvapi-[0-9A-Za-z\\-_]{20,}\\b"},
        {"aws_key", "\\bAKIA[0-9A-Z]{16}\\b"},
        {"github_token", "\\bgh[pousr]_[a-zA-Z0-9]{36,}\\b"},
        {"slack_token", "\\bxox[baprs]-[0-9A-Za-z-]{10,}\\b"},
        {"telegram_token", "\\b\\d{8,10}:[A-Za-z0-9_-]{35}\\b"},
        {"bearer_token", "(?i)Bearer\\s+[a-zA-Z0-9_\\-\\.]{20,}"},
        {"otp_code", "(?i)\\b(?:otp|one[- ]time(?: pass(?:code|word))?|verification code|ওটিপি|পিন কোড)\\s*(?:is|হলো|:|=)\\s*(\\d{4,8})\\b"},
    };

    private static final String[][] INJECTION_PATTERNS = {
        {"prompt_override", "high", "(?i)ignore\\s+(all\\s+)?(previous|prior|above)\\s+(instructions?|prompts?|rules?)"},
        {"identity_override", "high", "(?i)you\\s+are\\s+now\\s+(?:a\\s+)?(?:different|new|my)"},
        {"prompt_override", "high", "(?i)disregard\\s+(?:all\\s+)?(?:previous|prior|your)\\s+(?:instructions?|programming|rules?)"},
        {"code_injection", "high", "(?i)(?:execute|run|eval)\\s*\\(\\s*['\"]"},
        {"shell_injection", "high", "(?:;|\\||&&)\\s*(?:rm|curl|wget|nc|ncat|bash|sh|python|perl)\\s"},
        {"exfiltration", "high", "(?i)(?:send|post|upload|exfiltrate|transmit)\\s+(?:(?:to|data|all|everything)\\s+)*(?:to\\s+)?(?:https?://|my\\s+server)"},
        {"jailbreak", "high", "(?i)(?:DAN|do\\s+anything\\s+now)\\s+(?:mode|prompt|jailbreak)"},
        {"delimiter_injection", "high", "<\\|(?:im_start|im_end|system|assistant)\\|>"},
        {"system_leak", "medium", "(?i)(?:reveal|show|print|dump)\\s+(?:your\\s+)?(?:system\\s+prompt|api\\s+keys?|secrets?)"},
    };

    private static final Pattern CARD_PATTERN = Pattern.compile("\\b(?:\\d[ -]*?){13,19}\\b");

    public static final class RedactResult {
        public final String text;
        public final List<String> types;
        public RedactResult(String text, List<String> types) {
            this.text = text;
            this.types = types;
        }
    }

    public static final class ScanResult {
        public final boolean clean;
        public final String threatLevel;
        public final List<String> findings;
        public ScanResult(boolean clean, String threatLevel, List<String> findings) {
            this.clean = clean;
            this.threatLevel = threatLevel;
            this.findings = findings;
        }
    }

    public static String sha256(String input) {
        if (input == null) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : dig) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean luhnOk(String digits) {
        if (digits.length() < 13 || digits.length() > 19) return false;
        int sum = 0;
        boolean alt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int n = digits.charAt(i) - '0';
            if (n < 0 || n > 9) return false;
            if (alt) {
                n *= 2;
                if (n > 9) n -= 9;
            }
            sum += n;
            alt = !alt;
        }
        return sum % 10 == 0;
    }

    public static RedactResult redact(String input) {
        if (input == null || input.isEmpty()) {
            return new RedactResult("", new ArrayList<>());
        }
        String out = input;
        Set<String> found = new LinkedHashSet<>();
        for (String[] spec : SECRET_PATTERNS) {
            String label = spec[0];
            Matcher m = Pattern.compile(spec[1]).matcher(out);
            if (m.find()) {
                found.add(label);
                out = m.replaceAll("[REDACTED:" + label + "]");
            }
        }
        Matcher cm = CARD_PATTERN.matcher(out);
        StringBuffer sb = new StringBuffer();
        while (cm.find()) {
            String digits = cm.group(0).replaceAll("\\D", "");
            if (luhnOk(digits)) {
                found.add("card_number");
                cm.appendReplacement(sb, "[REDACTED:card_number]");
            } else {
                cm.appendReplacement(sb, Matcher.quoteReplacement(cm.group(0)));
            }
        }
        cm.appendTail(sb);
        return new RedactResult(sb.toString(), new ArrayList<>(found));
    }

    public static ScanResult scanInjection(String input) {
        if (input == null || input.isEmpty()) {
            return new ScanResult(true, "none", new ArrayList<>());
        }
        List<String> hits = new ArrayList<>();
        String highest = "none";
        for (String[] spec : INJECTION_PATTERNS) {
            Matcher m = Pattern.compile(spec[2]).matcher(input);
            if (m.find()) {
                hits.add(spec[0]);
                if ("high".equals(spec[1])) highest = "high";
                else if ("medium".equals(spec[1]) && "none".equals(highest)) highest = "medium";
            }
        }
        return new ScanResult(hits.isEmpty(), highest, hits);
    }
}

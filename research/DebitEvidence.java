package com.example.smartspend.lab;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.regex.*;

/** Experimental English templates. An unknown amount must never become a zero expense. */
public final class DebitEvidence {
    public enum State { DEBIT, IGNORE, REVIEW }
    public record Result(State state, long paise) {}
    private static final Pattern REF = Pattern.compile("(?i)\\bref(?:erence)?(?:\\s*(?:no\\.?|id))?[\\s:#-]+([0-9]{1,24})(?![\\w/-]|\\.[0-9])");
    public static String reference(String text) {
        Matcher m = REF.matcher(text);
        if (!m.find()) return "";
        String ref = m.group(1);
        return m.find() ? "" : ref;
    }
    static final Result IGNORE = new Result(State.IGNORE, 0);
    static final Result REVIEW = new Result(State.REVIEW, 0);
    private static final String MONEY =
        "(?:rs\\.?|inr|₹)\\s*((?:\\d{1,3}(?:,\\d{2})*,\\d{3}|\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d{1,2})?)(?!\\d|[.,]\\d)";
    private static final String EVENT = "\\b(?:debited|paid|spent|deducted|withdrawn)\\b";
    private static final Pattern LINK = Pattern.compile(EVENT+"\\s*(?:by\\s+|of\\s+|:\\s*)?"+MONEY+
        "|"+MONEY+"\\s+(?:(?:was|has been|is)\\s+)?"+EVENT);
    public static Result parse(String body) {
        if (body == null || body.trim().isEmpty()) return IGNORE;
        if (body.length() > 2048) return REVIEW;
        String s = body.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
        if (s.matches(".*\\b(?:smartspend|otp|one time password|verification code)\\b.*")) return IGNORE;
        if (s.matches(".*\\b(?:pending|processing|reversed|reversal|refunded|disputed)\\b.*")) return REVIEW;
        boolean negated = s.matches(".*\\bnot (?:been )?debited\\b.*");
        boolean failure = s.matches(".*\\b(?:failed|declined|unsuccessful|cancelled)\\b.*");
        if (negated || failure) {
            String rest = s.replaceAll("\\bnot (?:been )?debited\\b", "");
            return rest.matches(".*"+EVENT+".*") ? REVIEW : IGNORE;
        }
        if (s.matches(".*\\b(?:credited|cashback|refund)\\b.*"))
            return s.matches(".*"+EVENT+".*") ? REVIEW : IGNORE;
        Matcher m = LINK.matcher(s);
        if (!m.find()) return s.matches(".*(?:upi|"+EVENT+").*") ? REVIEW : IGNORE;
        String raw = m.group(1) == null ? m.group(2) : m.group(1);
        if (m.find()) return REVIEW;
        try {
            long amount = new BigDecimal(raw.replace(",", "")).movePointRight(2).longValueExact();
            return amount > 0 ? new Result(State.DEBIT, amount) : REVIEW;
        } catch (ArithmeticException overflow) { return REVIEW; }
    }
}

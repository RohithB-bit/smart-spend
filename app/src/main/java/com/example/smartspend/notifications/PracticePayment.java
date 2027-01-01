package com.example.smartspend.notifications;

import com.example.smartspend.lab.DebitEvidence;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Controlled practice SMS only. Sender matching does not authenticate a bank. */
public final class PracticePayment {
    public static String number(String raw) {
        if (raw == null) return "";
        String digits = raw.replaceAll("[ ()-]", "");
        if (!digits.matches("(?:[+]?91|0)?[6-9][0-9]{9}")) return "";
        return digits.substring(digits.length()-10);
    }

    static boolean hasUpi(String body) {
        return body != null && body.matches("(?is).*\\bUPI\\b.*");
    }
    enum Action { SKIP, REVIEW, SAVE, CREDIT }
    record Decision(Action action, long paise, String key) {}
    // A credit is a candidate for student review, never a budget increase.
    private static final String MONEY="(?:rs\\.?|inr|\u20b9)\\s*(\\d{1,8}(?:\\.\\d{1,2})?)";
    private static final Pattern REFS=Pattern.compile("(?i)\\b(?:ref(?:erence)?|utr|rrn)\\b");
    private static final Pattern IGNORE=Pattern.compile("(?i)\\b(?:otp|verification code|one time password|smartspend|sample only|example only|for illustration|collect request|payment due|not credited)\\b|\\b(?:will|to) be (?:debited|credited)\\b");
    private static final Pattern UNCERTAIN=Pattern.compile("(?i)\\b(?:pending|processing|disputed|reversed|reversal|refund(?:ed)?|status unknown|unconfirmed|not paid|not spent|never paid|not deducted|not withdrawn|not sent|not transferred|not charged|not received|scheduled|will be paid|would be debited|not yet debited|unsuccessful payment)\\b|\\?");
    private static final Pattern OTHER_EVENT=Pattern.compile("(?i)\\b(?:sent|transferred|charged|withdrawal)\\b");
    private static final Pattern INCOMING=Pattern.compile("(?i)\\b(?:credit(?:ed)?|received|deposited)\\b");
    private static final Pattern END=Pattern.compile("(?i)[.\\s]+(?:ref(?:erence)?|utr|rrn)(?:\\s*(?:no\\.?|id))?[\\s:#-]+(\\d{1,24})\\s*\\.?(?:\\s+(?:(?:avl|available)\\s+)?bal(?:ance)?[: ]+"+MONEY+"\\.?)?$");
    private static final Pattern NON_PAYMENT=Pattern.compile("(?i)^upi[ :]+(?:request (?:for|to pay) "+MONEY+" (?:has )?expired|payment of "+MONEY+" due(?: next (?:week|month)| tomorrow)?|offer: spend "+MONEY+" to earn points)(?: ref [0-9]{1,24})?\\.?$");
    private static final Pattern UNSAFE_STATUS=Pattern.compile("(?i)\\b(?:failed|declined|cancelled|canceled|unsuccessful|not|never|awaiting|requested|expired|due|request|scheduled|rejected|reverted|on hold|in progress)\\b");
    private static final Pattern OUTGOING=Pattern.compile("(?i)\\b(?:paid|debited|sent|charged|spent|withdrawn|deducted|transferred)\\b");
    private static final String NAME="[a-z][a-z.'-]{0,30}(?: [a-z][a-z.'-]{0,30}){0,3}";
    private static final String ACCOUNT="(?:your )?(?:a/c|account|acct)(?: [x*]{1,12}[0-9]{1,6})?";
    private static final Pattern PREFIX=Pattern.compile("(?i)^(?:upi[ :]+)?(?:(?:your account|account|a/c xx\\d+)[ :]+)?");
    private static final Pattern VIA=Pattern.compile("(?i)\\s+via upi$");
    private static final Pattern CREDIT_AFTER=Pattern.compile("(?i)"+MONEY+"\\s+(?:(?:successfully |was |has been )?credited(?: to "+ACCOUNT+"| by upi transfer)?|received(?: from "+NAME+")?|deposited)");
    private static final Pattern CREDIT_BEFORE=Pattern.compile("(?i)(?:is )?credited(?: by| with)? "+MONEY);
    private static final Pattern RECEIVED=Pattern.compile("(?i)received "+MONEY+"(?: from "+NAME+")?");
    private static final Pattern PAID_TO=Pattern.compile("(?i)"+MONEY+" (?:paid to "+NAME+"|debited from "+ACCOUNT+")");
    private static final Pattern DEBIT_AFTER=Pattern.compile("(?i)"+MONEY+" (?:sent|transferred) to [a-z]+");
    private static final Pattern DEBIT_BEFORE=Pattern.compile("(?i)(?:charged|withdrawal successful|successful payment) "+MONEY);
    private static final Pattern SUCCESS=Pattern.compile("(?i)(debit|credit|payment) of "+MONEY+" successful");
    private static final Pattern[] CREDITS={CREDIT_AFTER,CREDIT_BEFORE,RECEIVED};
    private static final Pattern[] DEBITS={DEBIT_AFTER,DEBIT_BEFORE,PAID_TO};
    private static Decision amount(String uid,String ref,String raw,Action action){
        long n=new java.math.BigDecimal(raw).movePointRight(2).longValueExact();
        return n>0 ? new Decision(action,n,key(uid,ref)) : new Decision(Action.SKIP,0,"");
    }
    static Decision evaluate(String uid,String enabled,String from,String body) {
        Decision skip = new Decision(Action.SKIP,0,"");
        if (uid == null || uid.isEmpty() || enabled == null || enabled.isEmpty()
                || !enabled.equals(number(from)) || !hasUpi(body))
            return skip;
        Decision uncertain=new Decision(Action.REVIEW,0,"");
        if(body.length()>2048)return uncertain;
        String text=body.trim().replaceAll("\\s+"," ");
        if(IGNORE.matcher(text).find() || NON_PAYMENT.matcher(text).matches())return skip;
        if(UNCERTAIN.matcher(text).find())return uncertain;
        var refs=REFS.matcher(text);
        boolean hasRef=refs.find();
        if(hasRef && refs.find())return uncertain;
        boolean incoming=INCOMING.matcher(text).find();
        if(incoming && OUTGOING.matcher(text).find())return uncertain;
        if(UNSAFE_STATUS.matcher(text).find()){
            return DebitEvidence.parse(text).state()==DebitEvidence.State.IGNORE &&
                    !INCOMING.matcher(text).find()?skip:uncertain;
        }
        var end=END.matcher(text);
        if(end.find()){
            String event=text.substring(0,end.start());
            event=VIA.matcher(PREFIX.matcher(event).replaceFirst("")).replaceFirst("");
            String id=end.group(1);
            var success=SUCCESS.matcher(event);
            if(success.matches())return amount(uid,id,success.group(2),
                    success.group(1).equalsIgnoreCase("credit")?Action.CREDIT:Action.SAVE);
            for(Pattern pattern:incoming?CREDITS:DEBITS){
                var m=pattern.matcher(event);
                if(m.matches())return amount(uid,id,m.group(1),incoming?Action.CREDIT:Action.SAVE);
            }
        }
        if(INCOMING.matcher(text).find())return hasRef?uncertain:skip;
        var evidence = DebitEvidence.parse(body);
        if(evidence.state()==DebitEvidence.State.DEBIT && OTHER_EVENT.matcher(text).find())return uncertain;
        if (evidence.state() == DebitEvidence.State.IGNORE) return skip;
        String ref = DebitEvidence.reference(body);
        if (evidence.state() != DebitEvidence.State.DEBIT || evidence.paise()>9999999999L)
            return new Decision(Action.REVIEW,0,"");
        if (ref.isEmpty()) {
            // Conflicting or malformed reference fields are unsafe to post under a new ID.
            boolean malformed = body.matches("(?is).*\\b(?:ref|reference|utr|rrn)\\b.*");
            return new Decision(Action.REVIEW,malformed ? 0 : evidence.paise(),"");
        }
        return new Decision(Action.SAVE,evidence.paise(),key(uid,ref));
    }
    static String key(String uid,String ref) {
        try {
            byte[] hash=MessageDigest.getInstance("SHA-256").digest(
                    ("practice04/"+uid+"/"+ref).getBytes(StandardCharsets.UTF_8));
            StringBuilder key=new StringBuilder("sms_");
            for(byte b:hash) key.append(Character.forDigit((b>>4)&15,16)).append(Character.forDigit(b&15,16));
            return key.toString();
        } catch(NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}



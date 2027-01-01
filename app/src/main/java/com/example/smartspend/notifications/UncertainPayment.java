package com.example.smartspend.notifications;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/** A hint is for display only. It is never a confirmed payment amount. */
record UncertainPayment(String direction,long hint,String id) {
    private static final Pattern IN=Pattern.compile("(?i)\\b(?:credit|credited|received|deposited)\\b");
    private static final Pattern OUT=Pattern.compile("(?i)\\b(?:debit|debited|paid|spent|sent|withdrawn|deducted|charged|transferred)\\b");
    private static final Pattern MONEY=Pattern.compile("(?i)(?:rs\\.?|inr|\\u20b9)\\s*([0-9][0-9,.]*)");
    private static final Pattern REF=Pattern.compile("(?i)\\b(?:ref(?:erence)?(?:\\s*(?:no\\.?|id))?|utr|rrn)\\b");
    static long paise(String input) {
        if(!input.matches("[0-9]{1,8}(?:\\.[0-9]{1,2})?"))return 0;
        return new BigDecimal(input).movePointRight(2).longValueExact();
    }
    static UncertainPayment inspect(String uid,String text) {
        if(text==null || text.length()>2048)return new UncertainPayment("Unknown",0,"");
        boolean in=IN.matcher(text).find(),out=OUT.matcher(text).find();
        String direction=in==out?"Unknown":in?"Possible credit":"Possible expense";
        var money=MONEY.matcher(text);
        long hint=0;
        if(money.find()){
            String raw=money.group(1).replaceFirst("[.,]$","");
            if(!money.find() && !text.matches("(?is).*\\b(?:balance|bal)\\b.*"))hint=paise(raw);
        }
        var marker=REF.matcher(text);
        String id="";
        if(marker.find()){
            var digits=Pattern.compile("^[\\s:#-]+([0-9]{1,24})(?=$|\\s|[.,;](?:\\s|$))")
                    .matcher(text.substring(marker.end()));
            if(digits.find()&&!marker.find())id=PracticePayment.key(uid,digits.group(1));
        }
        return new UncertainPayment(direction,hint,id);
    }
}

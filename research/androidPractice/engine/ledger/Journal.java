package ledger;

import static ledger.Model.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.YearMonth;
import java.util.*;
import java.util.zip.CRC32;
import java.util.stream.Collectors;

/** Portable, versioned, human-readable checkpoint. An atomic replace is required. */
public final class Journal {
    private Journal() {}
    private static String join(Object... parts) {
        return Arrays.stream(parts).map(Object::toString).collect(Collectors.joining("|"));
    }
    public static String encode(Event e) {
        String h=join(e.id(),e.seen());
        if (e instanceof Budget v) return join("B",h,v.period(),v.amount());
        if (e instanceof BudgetUpdate v) return join("U",h,v.period(),v.version(),v.amount());
        if (e instanceof Debit v) return join("D",h,v.at(),v.amount(),v.reference(),v.rank(),v.status());
        if (e instanceof Evidence v) return join("E",h,v.target(),v.reference(),v.rank(),v.status());
        if (e instanceof Answer v) return join("A",h,v.target(),v.kind(),v.other());
        if (e instanceof Credit v) {
            String shares=v.shares().stream().map(s->s.debitId()+":"+s.max()).collect(Collectors.joining(","));
            return join("C",h,v.at(),v.key(),v.amount(),v.kind(),v.excessIsIncome(),shares.isEmpty()?NONE:shares);
        }
        if (e instanceof ClassifyCredit v) {
            String shares=v.shares().stream().map(s->s.debitId()+":"+s.max()).collect(Collectors.joining(","));
            return join("R",h,v.key(),v.kind(),v.excessIsIncome(),shares.isEmpty()?NONE:shares);
        }
        if (e instanceof CancelCredit v) return join("X",h,v.at(),v.key());
        if (e instanceof Tick) return join("T",h);
        throw new IllegalArgumentException("unknown event");
    }
    // Strip the transport timestamp (field 3) but retain every economic field and event ID.
    static String deliveryIdentity(Event e) {
        String line=encode(e);
        int seenStart=line.indexOf('|',2);
        int seenEnd=line.indexOf('|',seenStart+1);
        return line.substring(0,seenStart)+(seenEnd<0 ? "" : line.substring(seenEnd));
    }
    private static long number(String s) { return Long.parseLong(s); }
    public static Event parse(String line) {
        String[] f=line.split("\\|",-1);
        try {
            String id=f[1]; long t=number(f[2]);
            Event event=switch(f[0]) {
                case "B" -> new Budget(id,t,YearMonth.parse(f[3]),number(f[4]));
                case "U" -> new BudgetUpdate(id,t,YearMonth.parse(f[3]),number(f[4]),number(f[5]));
                case "D" -> new Debit(id,t,number(f[3]),number(f[4]),f[5],Rank.valueOf(f[6]),Status.valueOf(f[7]));
                case "E" -> new Evidence(id,t,f[3],f[4],Rank.valueOf(f[5]),Status.valueOf(f[6]));
                case "A" -> new Answer(id,t,f[3],AnswerKind.valueOf(f[4]),f[5]);
                case "C" -> {
                    List<Share> shares=new ArrayList<>();
                    if (!NONE.equals(f[8])) for (String pair:f[8].split(",")) {
                        String[] fields=pair.split(":");
                        shares.add(new Share(fields[0],number(fields[1])));
                    }
                    yield new Credit(id,t,number(f[3]),f[4],number(f[5]),Kind.valueOf(f[6]),
                                     Boolean.parseBoolean(f[7]),shares);
                }
                case "R" -> {
                    List<Share> shares=new ArrayList<>();
                    if (!NONE.equals(f[6])) for (String pair:f[6].split(",")) {
                        String[] fields=pair.split(":");
                        shares.add(new Share(fields[0],number(fields[1])));
                    }
                    yield new ClassifyCredit(id,t,f[3],Kind.valueOf(f[4]),Boolean.parseBoolean(f[5]),shares);
                }
                case "X" -> new CancelCredit(id,t,number(f[3]),f[4]);
                case "T" -> new Tick(id,t);
                default -> throw new IllegalArgumentException("unknown type");
            };
            if (!encode(event).equals(line)) throw new IllegalArgumentException("noncanonical event");
            return event;
        } catch (RuntimeException ex) { throw new IllegalArgumentException("bad event: "+line,ex); }
    }
    public static List<Event> fixture(Path file) throws IOException {
        return Files.readAllLines(file,UTF_8).stream().filter(s->!s.isBlank() && !s.startsWith("#"))
                .map(Journal::parse).toList();
    }
    private static String notice(Notice n) {
        String base=join("N",n.number(),n.action(),n.issued(),n.period(),n.channel(),n.level(),n.budget(),n.corrects());
        return n.budgetVersion()==1 ? base : join(base,n.budgetVersion(),n.triggeredByUpdate());
    }
    private static String checksum(String body) {
        CRC32 crc=new CRC32(); crc.update(body.getBytes(UTF_8));
        return "END|"+crc.getValue();
    }
    private static String body(Prefix state,String header) {
        StringBuilder s=new StringBuilder(header).append('\n');
        for (Event e:state.events()) s.append(encode(e)).append('\n');
        for (Notice n:state.history()) s.append(notice(n)).append('\n');
        return s.toString();
    }
    public static void save(Ledger ledger, Path path) throws IOException {
        // Keep the narrowest format version sufficient to preserve historical migration boundaries.
        String header;
        if (ledger.globalCreditConflictCount()>0)
            header="SMARTSPEND|5|"+ledger.fixedLimitCount()+"|"+ledger.noRecoveryCount()+"|"
                    +ledger.strictRestateCount()+"|"+ledger.globalCreditConflictCount();
        else if (ledger.strictRestateCount()>0)
            header="SMARTSPEND|4|"+ledger.fixedLimitCount()+"|"+ledger.noRecoveryCount()+"|"+ledger.strictRestateCount();
        else if (ledger.noRecoveryCount()>0)
            header="SMARTSPEND|3|"+ledger.fixedLimitCount()+"|"+ledger.noRecoveryCount();
        else
            header="SMARTSPEND|2|"+ledger.fixedLimitCount();
        String body=body(ledger.prefix(),header);
        if (ledger.legacyCount()>0) body="LEGACY|"+ledger.legacyCount()+"\n"+body;
        Path dest=path.toAbsolutePath();
        Path tmp=Files.createTempFile(dest.getParent(),"spend",".part");
        try {
            Files.writeString(tmp,body+checksum(body)+"\n",UTF_8);
            try (var file=FileChannel.open(tmp,StandardOpenOption.WRITE)) { file.force(true); }
            Files.move(tmp,dest,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }
    public static Ledger load(Path file) throws IOException {
        String raw=Files.readString(file,UTF_8);
        int end=raw.lastIndexOf("END|");
        if (end<0 || !raw.substring(end).equals(checksum(raw.substring(0,end))+"\n"))
            throw new IOException("incomplete or corrupt checkpoint");
        String original=raw.substring(0,end);
        Ledger result=null;
        try {
            int boundary=0;
            if (original.startsWith("LEGACY|")) {
                int newline=original.indexOf('\n');
                boundary=Integer.parseInt(original.substring(7,newline));
                original=original.substring(newline+1);
            }
            int newline=original.indexOf('\n');
            String header=original.substring(0,newline);
            boolean v1=header.equals("SMARTSPEND|1");
            boolean v2=header.startsWith("SMARTSPEND|2|");
            boolean v3=header.startsWith("SMARTSPEND|3|");
            boolean v4=header.startsWith("SMARTSPEND|4|");
            boolean v5=header.startsWith("SMARTSPEND|5|");
            if (!v1 && !v2 && !v3 && !v4 && !v5) throw new IOException("unknown journal version");
            List<Event> events=new ArrayList<>();
            for (String line:original.split("\n")) {
                if (line.startsWith("SMARTSPEND|") || line.startsWith("N|")) continue;
                events.add(parse(line));
            }
            int n=events.size();
            if (boundary<0 || boundary>n) throw new IOException("invalid migration boundary");
            int fixed;
            int noRecovery=0;
            int strictRestate=0;
            int globalCredit=0;
            if (v1) {
                fixed=n;
            } else if (v2) {
                fixed=Integer.parseInt(header.substring("SMARTSPEND|2|".length()));
            } else if (v3) {
                String[] parts=header.split("\\|",-1);
                if (parts.length!=4) throw new IOException("invalid version 3 header");
                fixed=Integer.parseInt(parts[2]);
                noRecovery=Integer.parseInt(parts[3]);
            } else if (v4) {
                String[] parts=header.split("\\|",-1);
                if (parts.length!=5) throw new IOException("invalid version 4 header");
                fixed=Integer.parseInt(parts[2]);
                noRecovery=Integer.parseInt(parts[3]);
                strictRestate=Integer.parseInt(parts[4]);
            } else {
                String[] parts=header.split("\\|",-1);
                if (parts.length!=6) throw new IOException("invalid version 5 header");
                fixed=Integer.parseInt(parts[2]);
                noRecovery=Integer.parseInt(parts[3]);
                strictRestate=Integer.parseInt(parts[4]);
                globalCredit=Integer.parseInt(parts[5]);
            }
            if (fixed>n || fixed<boundary ||
                    noRecovery<0 || noRecovery>n ||
                    strictRestate<0 || strictRestate>n ||
                    globalCredit<0 || globalCredit>n ||
                    events.subList(0,fixed).stream().anyMatch(e->e instanceof BudgetUpdate))
                throw new IOException("inconsistent budget policy boundary");

            // Never manufacture or silently rewrite historical notices from a previous release.
            // Accept an older checkpoint only if complete replay under a valid historical release policy
            // reproduces the saved event and notice stream byte for byte.
            int[][] baseCandidates;
            if (v5) {
                baseCandidates=new int[][] {{boundary,fixed,noRecovery,strictRestate}};
            } else if (v4) {
                baseCandidates=new int[][] {{boundary,fixed,noRecovery,strictRestate}};
            } else if (v3) {
                baseCandidates=new int[][] {
                    {boundary,fixed,noRecovery,0},
                    {boundary,fixed,noRecovery,n}
                };
            } else if (v2) {
                baseCandidates=new int[][] {
                    {boundary,fixed,0,0},
                    {boundary,fixed,0,n},
                    {boundary,fixed,n,0},
                    {boundary,fixed,n,n}
                };
            } else {
                baseCandidates=boundary==0
                    ? new int[][] {
                        {0,fixed,0,0},
                        {0,fixed,0,n},
                        {0,fixed,n,0},
                        {0,fixed,n,n},
                        {n,fixed,n,0},
                        {n,fixed,n,n}
                    }
                    : new int[][] {
                        {boundary,fixed,0,0},
                        {boundary,fixed,0,n},
                        {boundary,fixed,n,0},
                        {boundary,fixed,n,n}
                    };
            }

            int[] creditOptions=v5 ? new int[] {globalCredit} : new int[] {0,n};
            search:
            for (int gc:creditOptions) {
                for (int[] c:baseCandidates) {
                    Ledger trial=Ledger.restore(events,c[0],c[1],c[2],c[3],gc);
                    if (original.equals(body(trial.prefix(),header))) {
                        result=trial;
                        break search;
                    }
                }
            }
            if (result==null)
                throw new IOException("historical decision or protocol mismatch; keep original");
        } catch (RuntimeException e) { throw new IOException("invalid event stream",e); }
        return result;
    }
}

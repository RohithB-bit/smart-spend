package ledger;

import static ledger.Model.*;
import java.nio.file.Path;

public final class Demo {
    private Demo() {}
    public static void main(String[] args) throws Exception {
        Ledger ledger=new Ledger();
        Path path=Path.of(args.length==0 ? "fixtures/reconcile.events" : args[0]);
        System.out.println("Event,arrival,period,lower,estimate,upper,income,worlds,quarantine");
        for (Event e:Journal.fixture(path)) {
            var issued=ledger.append(e);
            var snapshot=ledger.snapshot();
            for (var entry:snapshot.periods().entrySet()) {
                var p=entry.getValue();
                System.out.printf("%s,%d,%s,%s,%s,%s,%s,%d,%s%n",e.id(),snapshot.clock(),
                    entry.getKey(),p.spend().low(),p.spend().estimate(),p.spend().high(),
                    p.income().estimate(),snapshot.worlds(),snapshot.quarantine());
            }
            for (Notice n:issued) System.out.println("  "+n);
        }
        if (args.length>1) Journal.save(ledger,Path.of(args[1]));
    }
}

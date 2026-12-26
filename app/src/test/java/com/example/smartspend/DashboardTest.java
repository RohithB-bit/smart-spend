package com.example.smartspend;

import com.example.smartspend.firebase.BudgetThreshold;
import com.example.smartspend.utils.DashboardMoney;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class DashboardTest {
    @Test public void example() {
        assertEquals("₹1,900", DashboardMoney.format(5000 - 3100));
        assertEquals(62, DashboardMoney.percent(3100, 5000));
    }

    @Test public void currency() {
        assertEquals("−₹200.50", DashboardMoney.format(-200.50));
        assertEquals("₹0.01", DashboardMoney.format(0.01));
        assertEquals("₹0", DashboardMoney.format(0));
    }

    @Test public void progressMatchesAlerts() {
        for (double amount : new double[]{0, 3999.99, 4000, 4000.01, 4999.99, 5000, 5000.01}) {
            int percent = DashboardMoney.percent(amount, 5000);
            assertEquals(BudgetThreshold.next(amount, 5000, 0),
                    percent >= 100 ? 100 : percent >= 80 ? 80 : 0);
        }
    }

    @Test public void percentIsBounded() {
        assertEquals(0, DashboardMoney.percent(0, 0));
        assertEquals(100, DashboardMoney.percent(5010, 5000));
        assertEquals(80, DashboardMoney.percent(0.1 + 0.7, 1));
    }
}

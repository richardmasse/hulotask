package io.hulotask.examples.billing;

import io.hulotask.job.HulotaskJob;
import io.hulotask.job.HulotaskParam;
import io.hulotask.job.JobContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class BillingJobs {
    public enum Mode { SIMULATION, REAL }
    public record CloseReport(YearMonth month, Mode mode, int invoices, BigDecimal total) {}

    @HulotaskJob(id = "billing.close-month", name = "Clôture mensuelle",
            description = "Clôture comptable mensuelle : génère et totalise les factures du mois.",
            namespace = "cra", timeoutSeconds = 1800, retries = 2, retryDelaySeconds = 30, concurrency = 1)
    public CloseReport closeMonth(@HulotaskParam(value = "month", description = "Mois à clôturer (AAAA-MM)") YearMonth month,
                                  @HulotaskParam(value = "mode", description = "SIMULATION n'écrit rien", defaultValue = "SIMULATION") Mode mode,
                                  JobContext context) throws InterruptedException {
        context.log("Clôture de {} en mode {}", month, mode);
        int invoices = 0;
        BigDecimal total = BigDecimal.ZERO;
        for (int step = 1; step <= 10; step++) {
            context.checkCancelled();
            Thread.sleep(300);
            invoices += 12;
            total = total.add(BigDecimal.valueOf(1234.56 * step).setScale(2, RoundingMode.HALF_UP));
            context.progress(step * 10);
        }
        context.log("{} factures, total {} €", invoices, total);
        return new CloseReport(month, mode, invoices, total);
    }

    @HulotaskJob(id = "billing.send-reminders", name = "Relances clients",
            description = "Relance les clients en retard de paiement.", timeoutSeconds = 600,
            namespace = "cra")
    public String sendReminders(@HulotaskParam(value = "minimumDaysLate", defaultValue = "30") int minimumDaysLate,
                                @HulotaskParam(value = "channels", description = "email, sms…") List<String> channels,
                                JobContext context) {
        context.log("Relances au-delà de {} jours via {}", minimumDaysLate, channels);
        return "42 relances envoyées";
    }

    @HulotaskJob(id = "billing.export-ledger", name = "Export du grand livre",
            description = "Exporte le grand livre vers l'ERP.", timeoutSeconds = 900, retries = 3,
            namespace="cra")
    public void exportLedger(@HulotaskParam("month") YearMonth month, JobContext context) {
        context.log("Export du grand livre {} vers l'ERP", month);
    }
}

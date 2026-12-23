package io.hulotask.examples.billing;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** A business application exposing jobs to Hulotask with nothing but annotations and configuration. */
@SpringBootApplication
public class BillingApplication {
    public static void main(String[] args) { SpringApplication.run(BillingApplication.class, args); }
}

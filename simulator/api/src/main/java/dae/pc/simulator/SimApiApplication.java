package dae.pc.simulator;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * The simulator's API and web UI, see docs/spec/elections.md section 10.2. It changes the virtual clock and the
 * simulator's settings in the voters database, and asks sim-manager to read them again. Users sign in to voters-api
 * and need the simulator scope's READ role, or UPDATE to change anything.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class SimApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(SimApiApplication.class, args);
    }
}

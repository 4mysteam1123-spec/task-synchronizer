package org.tasksyncronizer.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jooq.JooqAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;

// JooqAutoConfiguration is excluded deliberately: jOOQ is on the classpath and
// a DataSource bean exists, so Boot would otherwise wire its jOOQ/Spring-JDBC
// integration (exception translator, transaction provider) — none of which this
// service uses, and whose spring-jdbc dependency it does not ship.
//
// UserDetailsServiceAutoConfiguration is excluded deliberately too: where no
// closed surface is enabled this service defines no UserDetailsService, and
// Boot would then create a `user` account with a generated password and print
// that password into the log (PUB-1.2, FAPI-11.5) — the same class of defect as
// a known password. Where a closed surface is enabled it already backs off
// before the one account this service defines, so excluding it changes nothing.
@SpringBootApplication(exclude = {JooqAutoConfiguration.class, UserDetailsServiceAutoConfiguration.class})
public class Application {

    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}

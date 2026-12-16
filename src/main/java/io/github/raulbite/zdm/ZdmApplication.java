package io.github.raulbite.zdm;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class ZdmApplication {
    public static void main(String[] args) {
        SpringApplication.run(ZdmApplication.class, args);
    }
}

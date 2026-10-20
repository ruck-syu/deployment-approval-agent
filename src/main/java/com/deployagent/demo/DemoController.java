package com.deployagent.demo;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/demo")
@Tag(name = "Demo")
public class DemoController {

    private final DemoSeeder seeder;
    private final DemoProperties demo;

    public DemoController(DemoSeeder seeder, DemoProperties demo) {
        this.seeder = seeder;
        this.demo = demo;
    }

    @PostMapping("/seed")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create the six sample scenarios (demo mode only)")
    public List<DemoSeeder.SeededScenario> seed() {
        if (!demo.enabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Demo endpoints are disabled");
        }
        return seeder.seed();
    }
}

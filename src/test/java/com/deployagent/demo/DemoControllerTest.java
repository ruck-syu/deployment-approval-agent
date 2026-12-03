package com.deployagent.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class DemoControllerTest {

    @Test
    void seedingIsUnavailableOutsideDemoMode() {
        DemoSeeder seeder = mock(DemoSeeder.class);
        DemoController controller = new DemoController(seeder, new DemoProperties(false, false));

        assertThatThrownBy(controller::seed)
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verifyNoInteractions(seeder);
    }
}

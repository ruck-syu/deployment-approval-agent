package com.deployagent.context.github;

import static org.assertj.core.api.Assertions.assertThat;

import com.deployagent.context.DiffTool;
import com.deployagent.context.mock.MockContextStore;
import com.deployagent.context.mock.MockDiffTool;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.client.RestClientAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** The flag alone decides which diff tool the context gatherer gets; the mock stays available to delegate to. */
class GitHubDiffToolWiringTest {

    @Configuration
    @EnableConfigurationProperties(GitHubProperties.class)
    @Import({MockContextStore.class, MockDiffTool.class, GitHubDiffTool.class})
    static class Tools {
    }

    final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class,
                    HttpMessageConvertersAutoConfiguration.class, RestClientAutoConfiguration.class))
            .withUserConfiguration(Tools.class);

    @Test
    void mockDiffToolByDefault() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(GitHubDiffTool.class);
            assertThat(context.getBean(DiffTool.class)).isInstanceOf(MockDiffTool.class);
        });
    }

    @Test
    void gitHubDiffToolWhenEnabled() {
        runner.withPropertyValues("app.context.github.enabled=true", "app.context.github.repositories=acme/shop")
                .run(context -> {
                    assertThat(context.getBean(DiffTool.class)).isInstanceOf(GitHubDiffTool.class);
                    assertThat(context.getBean(GitHubProperties.class).repositories()).containsExactly("acme/shop");
                });
    }
}

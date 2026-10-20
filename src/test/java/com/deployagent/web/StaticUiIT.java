package com.deployagent.web;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.deployagent.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

class StaticUiIT extends IntegrationTest {

    @Autowired
    MockMvc mvc;

    @Test
    void rootServesTheDeploymentList() throws Exception {
        mvc.perform(get("/")).andExpect(forwardedUrl("index.html"));
        mvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Load demo scenarios")));
    }

    @Test
    void detailPageAndScriptsAreServed() throws Exception {
        mvc.perform(get("/deployment.html")).andExpect(status().isOk());
        mvc.perform(get("/app.js")).andExpect(status().isOk())
                .andExpect(content().string(containsString("Server is waking up")));
        mvc.perform(get("/config.js")).andExpect(status().isOk());
        mvc.perform(get("/styles.css")).andExpect(status().isOk());
    }
}

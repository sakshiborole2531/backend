package com.gxp.appstudio;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Starts the whole application on a test database that has the schema of database/001_create_schema.sql.
 * Set APPSTUDIO_TEST=true and the variables of docs/SETUP.md, including the profile "demo".
 */
@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "APPSTUDIO_TEST", matches = "true")
class ApplicationWiringTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void apiIsClosedWithoutSignIn() throws Exception {
        mvc.perform(get("/api/v1/records").param("applicationId", "x")).andExpect(status().isUnauthorized());
        mvc.perform(get("/studio/appstudio.html")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/env")).andExpect(status().is4xxClientError());
    }

    @Test
    void healthIsOpenAndPagesHaveAContentPolicy() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(header().exists("Content-Security-Policy"));
    }

    @Test
    void wrongPasswordHasTheErrorFormatOfTheApi() throws Exception {
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"nobody\",\"password\":\"x\"}")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void sampleUserSignsInAndReadsApplications() throws Exception {
        String body = "{\"userId\":\"anita.rao\",\"password\":\"" + System.getenv("APPSTUDIO_DEMO_PASSWORD") + "\"}";
        String answer = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String token = answer.replaceAll(".*\"token\":\"([^\"]+)\".*", "$1");
        mvc.perform(get("/api/v1/applications").header("Authorization", "Bearer " + token)).andExpect(status().isOk()).andExpect(jsonPath("$[0].name").exists());
    }
}

package io.github.raulbite.zdm.punch;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(PunchController.class)
class PunchControllerTest {

    @Autowired MockMvc mvc;
    @MockitoBean PunchService punches;

    static final String VALID = """
            {"employeeCode":"E1","punchedAt":"2026-03-01T13:00:00Z","siteZone":"America/New_York","type":"IN"}
            """;

    @Test
    void createsAPunch() throws Exception {
        given(punches.create(any())).willReturn(new Punch(7, "E1", Instant.parse("2026-03-01T13:00:00Z"),
                ZoneId.of("America/New_York"), PunchType.IN));

        mvc.perform(post("/punches").contentType(MediaType.APPLICATION_JSON).content(VALID))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(7))
                .andExpect(jsonPath("$.punchedAt").value("2026-03-01T13:00:00Z"))
                .andExpect(jsonPath("$.siteZone").value("America/New_York"));
    }

    @Test
    void rejectsMissingAndOversizedFields() throws Exception {
        mvc.perform(post("/punches").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeCode\":\"\",\"siteZone\":\"UTC\",\"type\":\"IN\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/punches").contentType(MediaType.APPLICATION_JSON)
                        .content(VALID.replace("\"E1\"", "\"" + "E".repeat(33) + "\"")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(punches);
    }

    @Test
    void rejectsUnknownTimeZoneAndPunchType() throws Exception {
        mvc.perform(post("/punches").contentType(MediaType.APPLICATION_JSON)
                        .content(VALID.replace("America/New_York", "Mars/Olympus")))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/punches").contentType(MediaType.APPLICATION_JSON)
                        .content(VALID.replace("\"IN\"", "\"LUNCH\"")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(punches);
    }

    @Test
    void correctingAMissingPunchIsNotFound() throws Exception {
        given(punches.correct(eq(99L), any())).willThrow(new PunchNotFoundException(99));

        mvc.perform(put("/punches/99").contentType(MediaType.APPLICATION_JSON).content(VALID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("punch 99 does not exist"));
    }

    @Test
    void boundsTheListLimit() throws Exception {
        mvc.perform(get("/punches").param("employee", "E1").param("limit", "500"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/punches").param("employee", "E1").param("limit", "0"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownPunchIsNotFound() throws Exception {
        mvc.perform(get("/punches/12345")).andExpect(status().isNotFound());
    }
}

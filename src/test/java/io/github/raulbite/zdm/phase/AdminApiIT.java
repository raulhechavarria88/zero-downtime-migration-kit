package io.github.raulbite.zdm.phase;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.raulbite.zdm.support.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class AdminApiIT extends PostgresIntegrationTest {

    @Autowired MockMvc mvc;

    @Test
    void reportsAndMovesThePhase() throws Exception {
        mvc.perform(get("/admin/migration/phase"))
                .andExpect(jsonPath("$.phase").value("LEGACY_ONLY"))
                .andExpect(jsonPath("$.outboxBacklog").value(0));
        mvc.perform(put("/admin/migration/phase/DUAL_WRITE_READ_LEGACY"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phase").value("DUAL_WRITE_READ_LEGACY"));
    }

    @Test
    void refusesToSkipAPhase() throws Exception {
        mvc.perform(put("/admin/migration/phase/NEW_ONLY"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("LEGACY_ONLY -> NEW_ONLY skips a step"));
    }

    @Test
    void refusesAnUnknownPhase() throws Exception {
        mvc.perform(put("/admin/migration/phase/HALFWAY")).andExpect(status().isBadRequest());
    }

    @Test
    void refusesBackfillBeforeDualWrite() throws Exception {
        mvc.perform(post("/admin/migration/backfill")).andExpect(status().isConflict());
    }

    @Test
    void startsBackfillAndReportsItsExecution() throws Exception {
        mvc.perform(put("/admin/migration/phase/DUAL_WRITE_READ_LEGACY"));
        mvc.perform(post("/admin/migration/backfill"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.job").value("backfillJob"))
                .andExpect(jsonPath("$.executionId").isNumber());
    }

    @Test
    void unknownJobsAndRunsAreNotFound() throws Exception {
        mvc.perform(get("/admin/migration/jobs/999999")).andExpect(status().isNotFound());
        mvc.perform(get("/admin/migration/reconcile/999999")).andExpect(status().isNotFound());
        mvc.perform(post("/admin/migration/jobs/999999/stop")).andExpect(status().isConflict());
    }
}

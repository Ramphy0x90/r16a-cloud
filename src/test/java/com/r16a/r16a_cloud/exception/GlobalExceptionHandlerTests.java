package com.r16a.r16a_cloud.exception;

import com.r16a.r16a_cloud.storage.StoredObjectNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTests {

    private static final String KEY = "users/owner-id/file-id";
    private static final String CLIENT_MESSAGE = "Parent must be a directory.";

    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new FailingController())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void storageFailuresDoNotRevealTheKey() throws Exception {
        mockMvc.perform(get("/failure"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().string(not(containsString("owner-id"))));
    }

    @Test
    void missingObjectsDoNotRevealTheKey() throws Exception {
        mockMvc.perform(get("/missing"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString("owner-id"))));
    }

    @Test
    void invalidRequestsAreBadRequestsWithTheirMessage() throws Exception {
        mockMvc.perform(get("/invalid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(CLIENT_MESSAGE));
    }

    @RestController
    private static class FailingController {

        @GetMapping("/failure")
        void failure() {
            throw new StorageException("Failed to read object: " + KEY);
        }

        @GetMapping("/missing")
        void missing() {
            throw new StoredObjectNotFoundException(KEY);
        }

        @GetMapping("/invalid")
        void invalid() {
            throw new InvalidStorageRequestException(CLIENT_MESSAGE);
        }
    }
}

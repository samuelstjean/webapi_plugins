package org.ohdsi.webapi.cohortdefinition;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Test stand-in for WebAPI's class of the same name, with the same mappings. */
@RestController
@RequestMapping("/cohortsample")
public class CohortSampleService {
    public int calls;

    @GetMapping({"/{cohortDefinitionId}/{sourceKey}", "/{cohortDefinitionId}/{sourceKey}/{sampleId}",
            "/has-samples/{cohortDefinitionId}", "/has-samples/{cohortDefinitionId}/{sourceKey}"})
    public String read() {
        calls++;
        return "sample";
    }

    @PostMapping({"/{cohortDefinitionId}/{sourceKey}", "/{cohortDefinitionId}/{sourceKey}/{sampleId}/refresh"})
    public String write() {
        calls++;
        return "sample";
    }

    @DeleteMapping({"/{cohortDefinitionId}/{sourceKey}", "/{cohortDefinitionId}/{sourceKey}/{sampleId}"})
    public void delete() {
        calls++;
    }
}

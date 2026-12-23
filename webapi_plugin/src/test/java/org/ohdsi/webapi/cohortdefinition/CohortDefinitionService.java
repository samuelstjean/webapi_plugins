package org.ohdsi.webapi.cohortdefinition;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Test stand-in for WebAPI's class of the same name, with the same mapping. */
@RestController
@RequestMapping("/cohortdefinition")
public class CohortDefinitionService {
    public int calls;

    @GetMapping("/{id}/report/{sourceKey}/demographics")
    public String demographics(@RequestParam("ccGenerateId") String ccGenerateId) {
        calls++;
        return "done";
    }
}

package org.ohdsi.webapi.cohortcharacterization;

import org.ohdsi.webapi.cohortcharacterization.dto.CcExportDTO;
import org.ohdsi.webapi.cohortcharacterization.dto.CohortCharacterizationDTO;
import org.ohdsi.webapi.common.generation.CommonGenerationDTO;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Test stand-in for WebAPI's class of the same name, with the same mappings. */
@RestController
@RequestMapping("/cohort-characterization")
public class CcController {
    public int calls;

    @PostMapping
    public String create(@RequestBody CohortCharacterizationDTO dto) {
        return answer();
    }

    @PutMapping("/{id}")
    public String update(@RequestBody CohortCharacterizationDTO dto) {
        return answer();
    }

    @PostMapping("/import")
    public String doImport(@RequestBody CcExportDTO dto) {
        return answer();
    }

    @PostMapping("/{id}/generation/{sourceKey}")
    public String generate() {
        return answer();
    }

    @DeleteMapping("/{id}/generation/{sourceKey}")
    public String cancel() {
        return answer();
    }

    @GetMapping({"/generation/{generationId}/design",
            "/generation/{generationId}/result", "/generation/{generationId}/temporalresult",
            "/generation/{generationId}/explore/prevalence/{analysisId}/{cohortId}/{covariateId}"})
    public String ofARun() {
        return answer();
    }

    @PostMapping({"/generation/{generationId}/result", "/generation/{generationId}/result/export"})
    public String results() {
        return answer();
    }

    @GetMapping("/generation/{generationId}")
    public CommonGenerationDTO run(@PathVariable("generationId") Long id) {
        answer();
        return new CommonGenerationDTO(id, "invalid number: Jane Doe");
    }

    @GetMapping("/{id}/generation")
    public List<CommonGenerationDTO> runs() {
        answer();
        return List.of(new CommonGenerationDTO(1L, "invalid number: Jane Doe"),
                new CommonGenerationDTO(2L, "disk full"), new CommonGenerationDTO(1L, ""));
    }

    private String answer() {
        calls++;
        return "done";
    }
}

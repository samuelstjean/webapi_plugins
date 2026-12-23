package org.ohdsi.webapi.feanalysis;

import org.ohdsi.webapi.feanalysis.dto.FeAnalysisDTO;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Test stand-in for WebAPI's class of the same name, with the same mappings. */
@RestController
@RequestMapping("/feature-analysis")
public class FeAnalysisController {
    public int calls;

    @PostMapping
    public String create(@RequestBody FeAnalysisDTO dto) {
        return answer();
    }

    @PutMapping("/{id}")
    public String update(@PathVariable("id") Integer id, @RequestBody FeAnalysisDTO dto) {
        return answer();
    }

    @GetMapping("/{id}")
    public String get(@PathVariable("id") Integer id) {
        return answer();
    }

    @DeleteMapping("/{id}")
    public String delete(@PathVariable("id") Integer id) {
        return answer();
    }

    @GetMapping("/{id}/copy")
    public String copy(@PathVariable("id") Integer id) {
        return answer();
    }

    private String answer() {
        calls++;
        return "done";
    }
}

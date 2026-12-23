package org.ohdsi.webapi.person;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Test stand-in for WebAPI's class of the same name, with the same mapping. */
@RestController
@RequestMapping("/{sourceKey}/person")
public class PersonService {
    public int calls;

    @GetMapping("/{personId}")
    public String getPersonProfile(@PathVariable("sourceKey") String sourceKey,
                                   @PathVariable("personId") String personId) {
        calls++;
        return "profile";
    }
}

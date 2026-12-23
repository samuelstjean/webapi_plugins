package org.ohdsi.webapi.dataaccess;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.context.ApplicationContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/** The types of the feature analyses in WebAPI's database, read through its own entities. */
class StoredAnalyses {

    private static final String OF_ANALYSES = "select a.type from FeAnalysisEntity a where a.id in :id";
    private static final String WITH_DESIGNS = "select a.type from FeAnalysisWithStringEntity a where a.design in :id";
    private static final String IN_CHARACTERIZATION =
            "select a.type from CcFeAnalysisEntity c join c.featureAnalysis a where c.cohortCharacterization.id = :id";
    private static final String COHORT_RUN =
            "select g.ccGenerateId from CohortGenerationInfo g where g.ccGenerateId = :id";
    private static final String RUN = "select g.id from CcGenerationEntity g where g.id = :id";
    private static final String DESIGN_OF_RUN =
            "select i.info.design from AnalysisGenerationInfoEntity i where i.id = :id";

    private final ApplicationContext ctx;
    private final ObjectMapper json = new ObjectMapper();

    StoredAnalyses(ApplicationContext ctx) {
        this.ctx = ctx;
    }

    /** Those that do not exist are left out. */
    Collection<?> typesOfAnalyses(Collection<Integer> ids) {
        return query(OF_ANALYSES, ids);
    }

    /** The analyses with exactly one of these texts as their design: a built-in analysis's name, or custom SQL. */
    Collection<?> typesWithDesigns(Collection<String> designs) {
        return query(WITH_DESIGNS, designs);
    }

    Collection<?> typesInCharacterization(long id) {
        return query(IN_CHARACTERIZATION, id);
    }

    /**
     * As they were when the characterization ran, whatever it contains now.
     * Empty if there is no such run; a null type if its design was not kept.
     */
    Collection<String> typesInRun(long id) throws IOException {
        if (query(RUN, id).isEmpty()) {
            return List.of();
        }
        List<?> design = query(DESIGN_OF_RUN, id);
        return design.isEmpty() || design.get(0) == null
                ? Collections.singletonList(null) : typesInDesign((String) design.get(0));
    }

    /**
     * As typesInRun, for a report that reads results without checking that the
     * run exists. Cohort generation makes such results too, of built-in
     * analyses only. A run WebAPI knows nothing about gives a null type.
     */
    Collection<String> typesInReportedRun(long id) throws IOException {
        Collection<String> types = typesInRun(id);
        return types.isEmpty() && query(RUN, id).isEmpty() && query(COHORT_RUN, id).isEmpty()
                ? Collections.singletonList(null) : types;
    }

    Collection<String> typesInDesign(String design) throws IOException {
        JsonNode analyses = json.readTree(design).get("featureAnalyses");
        if (analyses == null || !analyses.isArray()) {
            return Collections.singletonList(null);
        }
        List<String> types = new ArrayList<>();
        analyses.forEach(analysis -> types.add(analysis.path("type").textValue()));
        return types;
    }

    /** Fails if WebAPI's entities no longer match the queries. */
    void check() {
        query(OF_ANALYSES, List.of(0));
        query(WITH_DESIGNS, List.of(""));
        query(COHORT_RUN, 0L);
        query(IN_CHARACTERIZATION, 0L);
        query(RUN, 0L);
        query(DESIGN_OF_RUN, 0L);
    }

    private List<?> query(String jpql, Object id) {
        try (EntityManager em = ctx.getBean(EntityManagerFactory.class).createEntityManager()) {
            return em.createQuery(jpql).setParameter("id", id).getResultList();
        }
    }
}

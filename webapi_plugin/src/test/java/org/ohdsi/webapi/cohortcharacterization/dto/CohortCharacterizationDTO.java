package org.ohdsi.webapi.cohortcharacterization.dto;

import org.ohdsi.webapi.feanalysis.dto.FeAnalysisDTO;

import java.util.Collection;

/** Test stand-in for WebAPI's class of the same name. Not a CcExportDTO there either. */
public class CohortCharacterizationDTO {
    private Long id;
    private Collection<FeAnalysisDTO> featureAnalyses;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Collection<FeAnalysisDTO> getFeatureAnalyses() {
        return featureAnalyses;
    }

    public void setFeatureAnalyses(Collection<FeAnalysisDTO> analyses) {
        this.featureAnalyses = analyses;
    }
}

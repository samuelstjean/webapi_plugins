package org.ohdsi.webapi.cohortcharacterization.dto;

import org.ohdsi.webapi.feanalysis.dto.FeAnalysisDTO;

import java.util.Collection;

/** Test stand-in for WebAPI's class of the same name. */
public class CcExportDTO {
    private Collection<FeAnalysisDTO> featureAnalyses;

    public Collection<FeAnalysisDTO> getFeatureAnalyses() {
        return featureAnalyses;
    }

    public void setFeatureAnalyses(Collection<FeAnalysisDTO> featureAnalyses) {
        this.featureAnalyses = featureAnalyses;
    }
}

package org.ohdsi.webapi.feanalysis.dto;

/** Test stand-in for WebAPI's class of the same name. */
public class FeAnalysisDTO {
    public enum Type { PRESET, CRITERIA_SET, CUSTOM_FE }

    private Integer id;
    private Type type;
    private Object design;

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public Type getType() {
        return type;
    }

    public void setType(Type type) {
        this.type = type;
    }

    public Object getDesign() {
        return design;
    }

    public void setDesign(Object design) {
        this.design = design;
    }
}

package org.ohdsi.webapi.common.generation;

/** Test stand-in for WebAPI's class of the same name. */
public class CommonGenerationDTO {
    private final Long id;
    private String exitMessage;

    public CommonGenerationDTO(Long id, String exitMessage) {
        this.id = id;
        this.exitMessage = exitMessage;
    }

    public Long getId() {
        return id;
    }

    public String getExitMessage() {
        return exitMessage;
    }

    public void setExitMessage(String exitMessage) {
        this.exitMessage = exitMessage;
    }
}

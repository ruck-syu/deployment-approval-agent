package com.deployagent.context;

import java.util.List;

/** Context tool: incidents for a service. */
public interface IncidentTool {

    int LOOKBACK_DAYS = 30;

    /** Incidents in the last {@value #LOOKBACK_DAYS} days, newest first. */
    List<Incident> getRecentIncidents(String service);
}

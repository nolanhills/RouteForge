export const incidentNames = {
    TRAFFIC_CONGESTION: "Traffic congestion",
    ROAD_CLOSURE: "Road closure",
    FLAT_TIRE: "Flat tire",
    SICK_DRIVER: "Driver called in sick",
    VEHICLE_BREAKDOWN: "Vehicle breakdown"
};

export const incidentStatuses = {
    ACTIVE: "Active",
    RESOLVED: "Resolved",
    INTERRUPTED: "Ended with driver removal",
    REQUIRES_INTERVENTION: "Requires intervention"
};

export const incidentPresets = {
    INCIDENT_FREE: {name: "Incident-free", help: "No disruptions (0×)."},
    REALISTIC: {name: "Realistic", help: "Base incident probabilities (1×)."},
    CHALLENGING: {name: "Challenging", help: "Twice the base probabilities (2×)."},
    STRESS_TEST: {name: "Stress test", help: "Four times the base probabilities (4×)."}
};

export function newIncidents(incidents, previous) {
    const announced = new Set(previous.map(incident => incident.id));
    return incidents.filter(incident => !announced.has(incident.id));
}

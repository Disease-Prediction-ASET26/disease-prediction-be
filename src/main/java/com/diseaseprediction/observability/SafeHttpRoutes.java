package com.diseaseprediction.observability;

import java.util.Set;

/** Fixed HTTP methods and route templates approved for telemetry export. */
final class SafeHttpRoutes {
    static final String UNMATCHED_ROUTE = "/unmatched";
    static final Set<String> METHODS =
            Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
    static final Set<String> SERVER_ROUTES =
            Set.of(
                    "/api/me",
                    "/api/me/consents",
                    "/api/telemetry/client-errors",
                    "/api/invitations/lookup",
                    "/api/me/invitation",
                    "/api/doctor/slots",
                    "/api/doctor/slots/batch",
                    "/api/doctor/slots/{slotId}",
                    "/api/doctor/schedule",
                    "/api/availability",
                    "/api/appointments",
                    "/api/appointments/{appointmentId}/cancel",
                    "/api/doctor/reports",
                    "/api/doctor/reports/{reportId}",
                    "/api/doctor/reports/{reportId}/review",
                    "/api/admin/invitations",
                    "/api/admin/invitations/{invitationId}/resend",
                    "/api/admin/invitations/{invitationId}/revoke",
                    "/api/admin/users",
                    "/api/admin/users/{userId}/deactivate",
                    "/api/admin/users/{userId}/reactivate",
                    "/api/admin/doctors/{userId}/verify",
                    "/api/admin/audit-events",
                    "/api/admin/overview",
                    "/api/assessments",
                    "/api/assessments/followup",
                    "/api/assessments/{assessmentId}/report/send",
                    "/api/assessments/{assessmentId}",
                    UNMATCHED_ROUTE);
    static final Set<String> CLIENT_PATHS =
            Set.of("/predict", "/predict/followup", "/sessions/validate");
    static final Set<String> INTERNAL_SPANS =
            Set.of(
                    "assessment.profile.lookup",
                    "assessment.persistence.create",
                    "assessment.persistence.read",
                    "assessment.persistence.update",
                    "assessment.persistence.list",
                    "assessment.report.send");

    private SafeHttpRoutes() {}

    static String canonicalServerRoute(String requestUri) {
        if (requestUri == null || !requestUri.startsWith("/")) {
            return null;
        }
        if (SERVER_ROUTES.contains(requestUri)) {
            return requestUri;
        }

        String[] requestSegments = requestUri.split("/", -1);
        for (String route : SERVER_ROUTES) {
            String[] routeSegments = route.split("/", -1);
            if (requestSegments.length != routeSegments.length) {
                continue;
            }
            boolean matches = true;
            for (int index = 0; index < routeSegments.length; index++) {
                String routeSegment = routeSegments[index];
                if (routeSegment.startsWith("{") && routeSegment.endsWith("}")) {
                    matches &= !requestSegments[index].isEmpty();
                } else {
                    matches &= routeSegment.equals(requestSegments[index]);
                }
            }
            if (matches) {
                return route;
            }
        }
        return null;
    }
}

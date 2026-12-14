ARG KEYCLOAK_SOURCE
FROM ${KEYCLOAK_SOURCE}
ARG REALM_FILE=reboot-realm.json
COPY --chown=1000:0 ${REALM_FILE} /opt/keycloak/data/import/reboot-realm.json

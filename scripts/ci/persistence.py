#!/usr/bin/env python3
"""Integración destructiva exclusivamente en el espacio virgen de browser.sh."""

import http.client
import json
import os
import socket
from uuid import UUID


def check(condition: bool, message: str) -> None:
    if not condition:
        raise SystemExit(message)


def request(method, path, generation=None, body=None, status=200):
    headers = {"Content-Type": "application/json", "X-RetoLab": "1"}
    if generation:
        headers["X-RetoLab-Workspace"] = generation
    # Destino fijo, sin proxy, resolución DNS ni seguimiento de redirecciones.
    conn = http.client.HTTPConnection("127.0.0.1", 8741, timeout=15)
    try:
        conn.request(method, "/api/v1" + path, json.dumps(body) if body is not None else None, headers)
        response = conn.getresponse()
        check(response.status == status, f"{method} {path}: esperado {status}, recibido {response.status}")
        return json.load(response)
    finally:
        conn.close()


def main():
    check([name for _, name in socket.if_nameindex()] == ["lo"], "Se requiere un namespace con solo loopback.")
    check(os.environ.get("PGDATABASE") == os.environ.get("PGUSER") == "algora_ci"
          and os.environ.get("PGHOST") == "127.0.0.1" and os.environ.get("PGPORT") == "5432",
          "Solo se permite la base algora_ci del banco de pruebas.")
    # browser.sh obtiene esta generación por SQL tras comprobar el esquema vacío
    # y arrancar su propio backend. Una API distinta debe fallar antes de escribir.
    generation = os.environ.get("ALGORA_CI_FRESH_GENERATION")
    check(bool(generation), "Ejecuta esta prueba desde scripts/ci/browser.sh.")
    check(str(UUID(generation)) == request("GET", "/workspace")["generation"], "La API pertenece a otra base.")
    initial = request("GET", "/backup")["tables"]
    catalog_tables = {"problem", "problem_source", "test_case"}
    check(all(not rows for table, rows in initial.items() if table not in catalog_tables)
          and all(row["origin"] == "PUBLIC" for row in initial["test_case"])
          and not any(row["personal_only"] for row in initial["problem"]), "El espacio contiene datos personales.")

    problem = "/problems/116"
    draft = problem + "/draft?language=C"
    first = {"code": "int main(void) { return 0; }\n", "language": "C", "version": None}
    saved = request("PUT", draft, generation, first)
    revision = request("POST", problem + "/revisions", generation,
                       {"code": first["code"], "language": "C", "name": "Hito CI"}, 201)
    later = {**first, "version": saved["version"], "code": "int main(void) { return 1; }\n"}
    changed = request("PUT", draft, generation, later)
    conflict = request("PUT", draft, generation, {**later, "code": "// pestaña anterior"}, 409)
    check(conflict["code"] == "borrador_en_conflicto" and request("GET", draft) == changed,
          "El guardado obsoleto no preservó el borrador ganador.")
    restored = request("POST", problem + "/restorations", generation,
                       {"revisionId": revision["id"], "version": changed["version"]}, 201)
    new_revision = restored["revision"]
    check(new_revision["restoredFrom"] == revision["id"] and new_revision["id"] != revision["id"]
          and restored["draft"]["code"] == new_revision["code"] == first["code"]
          and new_revision["language"] == "C", "Restaurar debe crear una revisión vinculada.")
    official = request("POST", problem + "/official", generation, {
        "revisionId": revision["id"], "verdict": "AC", "date": "2025-01-01", "reference": "Declaración sintética CI",
    }, 201)
    backup = request("GET", "/backup")
    check(backup["version"] == 2 and len(backup["tables"]["revision"]) == 2, "Copia incompleta.")
    check(request("POST", "/backup", generation, backup, 409)["code"] == "conflicto",
          "Se permitió reemplazar un espacio ocupado.")

    empty = request("POST", "/personal-data/deletion", generation, {"confirmation": "BORRAR"})["generation"]
    check(empty != generation and request("GET", draft)["version"] is None, "El espacio no se vació.")
    # Una referencia oficial huérfana debe revertir toda la importación.
    invalid_rows = {**backup["tables"], "official_result": [
        {**backup["tables"]["official_result"][0], "revision_id": "00000000-0000-4000-8000-000000000001"},
    ]}
    request("POST", "/backup", empty, {**backup, "tables": invalid_rows}, 409)
    check(request("GET", "/workspace")["generation"] == empty and request("GET", draft)["version"] is None
          and not request("GET", problem + "/revisions"), "La copia inválida modificó el espacio.")

    backup["settings"]["allowAi"] = True
    workspace = request("POST", "/backup", empty, backup)
    check(workspace["generation"] not in (empty, generation) and not workspace["preferences"]["allowAi"],
          "La restauración debe rotar la generación y revocar el permiso remoto.")
    stale = request("PUT", draft, empty, {**first, "version": restored["draft"]["version"], "code": "// obsoleto"}, 409)
    check(stale["code"] == "espacio_cambiado" and request("GET", draft) == restored["draft"],
          "Una pestaña anterior modificó los datos restaurados.")
    for expected in [revision, new_revision]:
        check(request("GET", problem + "/revisions/" + expected["id"]) == expected, "La revisión cambió.")
    check(request("GET", problem + "/official") == [official] and official["revisionId"] == revision["id"],
          "Se perdió la relación con el veredicto declarado.")
    print("PostgreSQL: conflicto, historial, copia relacional, rollback y generación obsoleta: OK.")


if __name__ == "__main__":
    main()

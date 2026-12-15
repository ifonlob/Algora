#!/usr/bin/env python3
"""Integración destructiva exclusivamente en el espacio virgen de browser.sh."""

import http.client
import json
import os
import socket
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier
from uuid import UUID


def check(condition: bool, message: str) -> None:
    if not condition:
        raise SystemExit(message)


def request(method, path, generation=None, body=None, status=200, preferences_version=None):
    headers = {"Content-Type": "application/json", "X-RetoLab": "1"}
    if generation:
        headers["X-RetoLab-Workspace"] = generation
    if preferences_version:
        headers["X-RetoLab-Preferences-Version"] = preferences_version
    # Destino fijo, sin proxy, resolución DNS ni seguimiento de redirecciones.
    conn = http.client.HTTPConnection("127.0.0.1", 8741, timeout=15)
    try:
        conn.request(method, "/api/v1" + path, json.dumps(body) if body is not None else None, headers)
        response = conn.getresponse()
        allowed = (status,) if isinstance(status, int) else status
        check(response.status in allowed, f"{method} {path}: esperado {status}, recibido {response.status}")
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
    backup = request("GET", "/backup")
    initial = backup["tables"]
    catalog_tables = {"problem", "problem_source", "test_case"}
    check(all(not rows for table, rows in initial.items() if table not in catalog_tables)
          and all(row["origin"] == "PUBLIC" for row in initial["test_case"])
          and not any(row["personal_only"] for row in initial["problem"])
          and backup["settings"] == {"goal": "", "minutes": 25, "concepts": [],
                                    "intervals": [2, 7, 21], "allowAi": False, "dismissed": [],
                                    "recommender": "hibrido-v2"},
          "El espacio contiene datos personales.")

    generation = verify_plan_protection(generation, backup)
    verify_history(generation)


def verify_plan_protection(generation, backup):
    workspace = request("GET", "/workspace")
    defaults = workspace["preferences"]
    for changed in ({"goal": "Practicar fundamentos"}, {"minutes": 43}, {"concepts": ["Arrays"]},
                    {"intervals": [3, 10]}, {"dismissed": ["formato"]}, {"allowAi": True}):
        stored = request("PUT", "/workspace/preferences", generation, {**defaults, **changed},
                         preferences_version=workspace["preferencesVersion"])
        check(request("POST", "/backup", generation, backup, 409)["code"] == "conflicto",
              f"Se permitió reemplazar preferencias personales: {changed}.")
        workspace = request("GET", "/workspace")
        check(workspace == stored and workspace["generation"] == generation,
              "El rechazo cambió preferencias, versión o generación.")

    reset = request("PUT", "/workspace/preferences", generation, defaults,
                    preferences_version=workspace["preferencesVersion"])
    restored = request("POST", "/backup", generation, backup)
    check(restored["generation"] != generation and restored["preferences"] == defaults,
          "Restaurar sobre preferencias por defecto debe conservarlas y rotar la generación.")
    stale = request("PUT", "/workspace/preferences", generation, {**defaults, "goal": "Obsoleto"}, 409,
                    preferences_version=reset["preferencesVersion"])
    check(stale["code"] == "espacio_cambiado" and request("GET", "/workspace") == restored,
          "Las preferencias de la generación anterior no se deben poder guardar.")
    return verify_plan_race(restored, backup)


def verify_plan_race(workspace, backup):
    generation = workspace["generation"]
    defaults = workspace["preferences"]
    plan = {**defaults, "goal": "Plan concurrente"}
    ready = Barrier(2, timeout=10)

    def restore():
        ready.wait()
        return request("POST", "/backup", generation, backup, (200, 409))

    def save():
        ready.wait()
        return request("PUT", "/workspace/preferences", generation, plan, (200, 409),
                       preferences_version=workspace["preferencesVersion"])

    with ThreadPoolExecutor(max_workers=2) as pool:
        restoration = pool.submit(restore)
        saving = pool.submit(save)
        restored, stored = restoration.result(), saving.result()
    current = request("GET", "/workspace")
    if "generation" in stored:
        check(restored.get("code") == "conflicto" and current == stored
              and current["preferences"] == plan and current["generation"] == generation,
              "La restauración reescribió un plan confirmado concurrentemente.")
        current = request("PUT", "/workspace/preferences", generation, defaults,
                          preferences_version=current["preferencesVersion"])
    else:
        check(stored.get("code") == "espacio_cambiado" and current == restored
              and current["generation"] != generation and current["preferences"] == defaults,
              "Se guardó un plan con generación anterior tras restaurar.")
    print("PostgreSQL: preferencias personales protegidas y restauración en espacio vacío: OK.")
    return current["generation"]


def verify_history(generation):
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
    check(backup["version"] == 3 and len(backup["tables"]["revision"]) == 2, "Copia incompleta.")
    check(request("POST", "/backup", generation, backup, 409)["code"] == "conflicto",
          "Se permitió reemplazar un espacio ocupado.")

    empty = request("POST", "/personal-data/deletion", generation, {"confirmation": "BORRAR"})["generation"]
    check(empty != generation and request("GET", draft)["version"] is None, "El espacio no se vació.")
    # Una referencia oficial huérfana debe revertir toda la importación.
    invalid_rows = {**backup["tables"], "official_result": [
        {**backup["tables"]["official_result"][0], "revision_id": "00000000-0000-4000-8000-000000000001"},
    ]}
    title = request("GET", problem)["problem"]["title"]
    invalid_rows["problem"] = [{**row, "title": "Cambio que debe revertirse"} if row["id"] == 116 else row
                               for row in invalid_rows["problem"]]
    # La validación profunda rechaza la copia incoherente con 400 antes de escribir.
    request("POST", "/backup", empty, {**backup, "tables": invalid_rows}, 400)
    check(request("GET", "/workspace")["generation"] == empty and request("GET", draft)["version"] is None
          and not request("GET", problem + "/revisions") and request("GET", problem)["problem"]["title"] == title,
          "La copia inválida modificó el espacio.")

    expected_preferences = {**backup["settings"], "goal": "Objetivo de la copia", "minutes": 42}
    backup["settings"] = {**expected_preferences, "allowAi": True}
    legacy = {**backup, "version": 1,
              "tables": {table: rows for table, rows in backup["tables"].items()
                         if table != "learning_observation"}}
    for table in ("draft", "revision"):
        legacy["tables"][table] = [{key: value for key, value in row.items() if key != "language"}
                                   for row in backup["tables"][table]]
    legacy_workspace = request("POST", "/backup", empty, legacy)
    legacy_tables = request("GET", "/backup")["tables"]
    check(legacy_workspace["generation"] != empty and legacy_workspace["preferences"] == expected_preferences,
          "La restauración v1 no rotó la generación o no recuperó las preferencias de forma segura.")
    check(legacy_tables["draft"] == [{**backup["tables"]["draft"][0], "language": "JAVA"}]
          and {row["id"]: row for row in legacy_tables["revision"]} == {
              row["id"]: {**row, "language": "JAVA"} for row in backup["tables"]["revision"]
          }, "La restauración v1 no conservó los datos como Java.")
    empty = request("POST", "/personal-data/deletion", legacy_workspace["generation"],
                    {"confirmation": "BORRAR"})["generation"]
    workspace = request("POST", "/backup", empty, backup)
    check(workspace["generation"] not in (empty, generation) and workspace["preferences"] == expected_preferences,
          "La restauración debe rotar la generación y recuperar las preferencias con el permiso remoto desactivado.")
    stale = request("PUT", draft, empty, {**first, "version": restored["draft"]["version"], "code": "// obsoleto"}, 409)
    check(stale["code"] == "espacio_cambiado" and request("GET", draft) == restored["draft"],
          "Una pestaña anterior modificó los datos restaurados.")
    for expected in [revision, new_revision]:
        check(request("GET", problem + "/revisions/" + expected["id"]) == expected, "La revisión cambió.")
    check(request("GET", problem + "/official") == [official] and official["revisionId"] == revision["id"],
          "Se perdió la relación con el veredicto declarado.")
    request("PUT", "/workspace/preferences", workspace["generation"], {**expected_preferences, "goal": "", "minutes": 25},
            preferences_version=workspace["preferencesVersion"])

    print("PostgreSQL: conflicto, historial, copias v1/v2, rollback y generación obsoleta: OK.")


if __name__ == "__main__":
    main()

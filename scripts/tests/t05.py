"""Modelo finito T05. Sin red, JDBC ni credenciales. Ejecutar con python3 scripts/tests/t05.py."""
from itertools import permutations, product


def orders():
    # U reserva G1, C fin SQL, P publicación; R fin de sustitución, L limpieza;
    # S muestra de lectura, I devolución; A admisión, E intercambio.
    for steps in permutations("UCPRLSIAE"):
        u, c, p, r, l, s, i, a, e = map(steps.index, "UCPRLSIAE")
        # FOR SHARE impide que R confirme durante la escritura.
        if u < c < p and r < l and s < i and a < e and not u < r < c:
            yield steps


def check(steps, initial, candidate, commit, replace, cleanup, defect=None):
    # T0 y T1 pertenecen a G1. Cada una tiene su propio fijo de retorno.
    fallback = {"T0": "F0", "T1": "F1"}
    generation, pending, active = 1, False, initial
    expected = initial  # Especificación secuencial: solo cambian P válido y R confirmado.
    job = None

    def effective():
        return active if generation == 1 else fallback.get(active, active)

    for step in steps:
        if step == "U":
            pending = generation == 1
        elif step == "C" and pending:
            if commit:
                job = None  # UPDATE cancela el trabajo de la versión saliente.
            else:
                pending = False
        elif step == "P":
            success = pending and (generation == 1 or defect == "B1")
            pending = False
            if success:
                active = candidate
            if success != (commit and generation == 1):
                raise AssertionError("confirmación")
            if success:
                expected = candidate
        elif step == "R" and replace:
            if job is not None:
                return False  # Backup.requireIdle impide esta historia.
            generation = 2
            expected = fallback.get(expected, expected)
        elif step == "L" and replace and cleanup:
            pending = False
            active = fallback.get(active, active)
        elif step == "S":
            snapshot, observed, at_sample = active, effective(), expected
        elif step == "I":
            result = observed if snapshot == active else effective()
            if result not in (at_sample, expected):
                raise AssertionError("lectura")
        elif step == "A" and not (pending and generation == 1):
            job = effective()
        elif step == "E" and job is not None:
            usable = active if defect == "B2" else effective()
            if (job == usable) != (job == expected):
                raise AssertionError("proveedor")
            job = None
        if effective() != expected:
            raise AssertionError("estado")
    return True


if __name__ == "__main__":
    total = 0
    # En el modelo restore y delete son la misma sustitución de G.
    for order in orders():
        for case in product(("F", "T0"), ("T1", "nuevo-fijo"), (False, True), (False, True), (False, True)):
            total += check(order, *case)
    print(f"T05: {total} combinaciones admisibles")
    for defect, order, reason in [("B1", "UCRPLSIAE", "confirmación"), ("B2", "RSAEILUCP", "proveedor")]:
        try:
            check(order, "T0", "T1", True, True, True, defect)
        except AssertionError as error:
            if str(error) != reason:
                raise
            print(f"Control negativo {defect}: {order} detectado ({reason})")
        else:
            raise AssertionError(f"El modelo no detectó {defect}")

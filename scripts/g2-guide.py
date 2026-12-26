"""Guía interactiva sin red, sin credenciales y sin registro de respuestas."""
import shutil

for browser, commands in [
    ("Brave", ["brave-browser", "brave-browser-stable", "brave"]),
    ("Chrome", ["google-chrome", "google-chrome-stable"]),
]:
    print(browser, next((shutil.which(c) for c in commands if shutil.which(c)), "no detectado"))


def check(text):
    if input(text + " [sí/NO] ").strip().lower() not in ("sí", "si"):
        raise SystemExit("DETENER. Registrar solo el paso y causa anonimizados. Mantener D+.")


print("Ensayo guiado. No abre páginas ni cambia flags. Ver docs/juez-oficial-autorizacion-y-operacion.md.")
print("403/429: detener, preservar el bloqueo y la base, no reintentar ni reiniciar para eludirlo.")
check("¿G0 ratificada y G1 documentada para asistencia, lectura del ID, conservación y pruebas?")
check("¿G1 incluye WS propio sin cookies, cuota, vigencia y revocación verificadas?")
check("¿Existe una fuente de titularidad independiente, aprobada y probada antes del primer GET? El candidato actual carece de ella.")
check("¿Instancia de ensayo autorizada por separado, sin datos personales ni bloqueo previo?")
for browser in ("Brave con Shields activo", "Google Chrome"):
    print(browser, "· perfil temporal aislado, autentícate tú; nunca compartas la sesión.")
    check("¿ZIP verificado, puerto coincidente, solo storage, loopback y las dos páginas previstas?")
    check("¿ID permitido exacto, Ajustes → Juez oficial, cuenta propia y código de un uso en 90 s?")
    check("¿Popup Vinculada y, al volver a Ajustes sin recargar, Emparejada, sin código y con opción de desvincular?")
    for language in ("JAVA", "C", "CPP"):
        print(browser, language, "· solo problema propio permitido. Cualquier reto, login o formulario ambiguo: parar.")
        check("¿La cuota y el permiso cubren este ensayo?")
        check("¿Revisión local ejecutada, Bridge preparado, problema y lenguaje inequívocos en send.php?")
        check("¿Tras confirmar en popup coinciden código, huella y lenguaje, sin tocar archivo/comentario ni enviar?")
        check("¿Revisaste y pulsaste Enviar tú una sola vez, con redirección exacta a submission.php?id=numérico?")
        check("¿ID correlacionado una vez; WS sin cookies coincide en usuario, problema, lenguaje y resultado?")
        check("¿Unidades, fecha y ranking contrastados cuando proceda, sin raspar CE ni escribir aprendizaje aún?")
        check("¿Tras atestar y valorar repaso, un resultado DECLARADO y una observación en la sesión vinculada?")
    check("¿Desvinculación y flujo D+ comprobados, sin acceso residual del puente?")
print("Fin del recorrido. Requiere revisión de evidencias antes de certificar; no concede autorización.")

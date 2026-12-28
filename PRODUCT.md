# Algora

Aplicación web privada para practicar Java, C y C++ con los problemas de
¡Acepta el reto! La unidad de trabajo es un reto abierto con su borrador, muestras
y resultados asociados a revisiones. El catálogo permite elegir por ID o
volumen; las rutas aportan orientación y son opcionales.

El éxito es poder volver a una solución y continuar donde se dejó. La comparación
local explica discrepancias de formato y conserva la procedencia de las pruebas.
El resultado oficial se registra aparte y las señales de aprendizaje declaran
cuándo falta evidencia. La primera ayuda es una pregunta corta; enviar código
a un proveedor de IA es voluntario.

Plataforma web, con espacio de práctica Operate y textos de enunciado Read.
Stack: React, TypeScript, Vite,
CodeMirror 6, Spring Boot, PostgreSQL y un ejecutor local Linux con Bubblewrap y
cgroups v2. Interfaz y documentación de uso en español. Véase [README.md](README.md)
para instalación y [docs/verificacion.md](docs/verificacion.md) para cobertura.

## Lista de trabajo

- [x] **Práctica**: selección inicial de 22 retos con muestra, editor,
  ejecución real, comparación, guardado, historial, copia y registro oficial
  manual por revisión.
- [x] **Lenguajes**: Java predeterminado, C y C++; plantillas, borradores,
  compilación, ejecución e historial distinguen cada lenguaje.
- [x] **[Depuración interactiva](docs/depurador.md)**: pasos, pausas, pila,
  estructuras y vigilancias en una sesión local efímera con motores opcionales.
- [x] **Tutor y aprendizaje**: ayuda graduada, claves temporales desde Ajustes
  para NVIDIA o el proveedor de la instalación, recomendaciones por reglas,
  sesiones que se pueden suspender y retomar, perfil basado en evidencias y repasos.
- [x] **Descubrimiento**: listado dinámico de todos los volúmenes observados,
  importación por ficha o volumen, índice temático oficial, estimaciones
  provisionales diferenciadas y filtros independientes de las muestras.
- [ ] **Cobertura por ficha**: extender las muestras y la revisión didáctica
  más allá de la selección inicial. El descubrimiento de títulos no certifica
  ni analiza sus enunciados.
- [x] **Consolidación privada**: instalación local, respaldo, restauración,
  borrado explícito, estados de recuperación, temas y navegación por teclado.
  La restauración protege también un plan personal guardado como único dato.
- [ ] **Ampliaciones**: comprobadores especiales, **Algora Judge Bridge**
  (requisito funcional de `v1.2.0`, G0 ratificada el 26-12-2026; exige autorización
  acreditada `G1`, validación real en Chrome y Brave con Shields activo `G2` y verificación `G3`;
  `D+` manual permanece siempre disponible) y acceso remoto autenticado.

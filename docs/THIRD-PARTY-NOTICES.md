# Avisos de terceros

El paquete de distribución de Algora incluye los siguientes componentes de
terceros. El código propio de Algora se publica bajo la licencia MIT incluida
en el paquete (`LICENSE`); los contenidos del catálogo conservan sus
condiciones propias, descritas más abajo.

## Fuentes tipográficas (SIL Open Font License 1.1)

- **Manrope Variable** — Copyright 2019 The Manrope Project Authors.
  Licencia SIL Open Font License 1.1; el texto completo se incluye en
  `frontend/licenses/manrope-OFL.txt` dentro del paquete.
- **JetBrains Mono Variable** — JetBrains s.r.o. Licencia SIL Open Font
  License 1.1; el texto completo se incluye en
  `frontend/licenses/jetbrains-mono-OFL.txt` dentro del paquete.

## Bibliotecas de software

- **CodeMirror 6** y paquetes asociados (`@codemirror/*`, `@uiw/react-codemirror`):
  licencia MIT.
- **React, Vite, Spring Boot, PostgreSQL (cliente JDBC) y demás dependencias**
  declaradas en `frontend/package.json` / `backend/pom.xml`: cada dependencia
  conserva su licencia original (mayoritariamente MIT/Apache-2.0). Sin cambios.

## Contenidos del catálogo

Los enunciados, muestras y metadatos de problemas proceden de
[Acepta el Reto](https://aceptaelreto.com). El paquete incluye una selección
inicial de 22 fichas (`catalogo-inicial.json`) para el primer arranque; el
resto se descubre e importa desde el sitio oficial en tiempo de ejecución,
conforme a sus condiciones. No se redistribuyen soluciones del juez ni
baterías privadas de pruebas.

## No incluido

El paquete no contiene JDK, compiladores, bases de datos personales, copias
del cuaderno, credenciales ni claves. Esas piezas las aporta la instalación
local de cada usuario.
- **clangd (LLVM)**: dependencia opcional externa, bajo
  [Apache-2.0 con excepción LLVM](https://llvm.org/LICENSE.txt). No se
  incluye en el paquete. El análisis Java usa las APIs de compilador del
  OpenJDK 17 instalado; Algora no redistribuye el JDK.

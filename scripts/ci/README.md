# REBOOT-60 fase 2

Desde la raiz ejecutar `python -B -m unittest discover -s scripts/ci`.
El comando `python -B scripts/ci/changes.py` imprime una linea por output.
Usa Python 3.12 y Git con historial completo.

- CI compara BASE_SHA y HEAD_SHA completos. GITHUB_EVENT_NAME=push usa
  el SHA previo al push. pull_request usa el ancestro comun. workflow_dispatch,
  referencias invalidas y rutas desconocidas seleccionan validacion completa.
- services.json registra modulo Maven, puerto y proveedores de contratos.
  Los cambios de contrato validan tambien consumidores y clientes.
  Electron y Android empaquetan Web. Ambos entornos usan los modulos Terraform.
- services, frontend_clients, terraform_envs y tests son arrays JSON ordenados.
  Usar fromJSON como eje de matriz tras comprobar que el output difiere de [].
  desktop corresponde a Electron. tests admite backend y playwright.
  Los jobs actuales mantienen sus booleanos y Terraform valida todos los directorios.
  Playwright queda seleccionado para integracion posterior.
- cd_qa y cd_prod son informativos. Las variables de repositorio
  LAST_SUCCESSFUL_QA_SHA y LAST_SUCCESSFUL_PROD_SHA deben representar el ultimo
  despliegue completo verificado de cada entorno. No adelantarlas tras CI,
  despliegues parciales ni fallos. Esta fase no escribe estas variables.
  Sin un ancestro valido, baseline_valid=false y se enumeran todos los candidatos.
  Las pruebas, Compose local y workflows por si solos no generan artefactos de CD.
  El job AWS previo conserva sus filtros legacy para QA y la opcion manual.
  No consume los candidatos nuevos.

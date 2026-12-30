# Repetir el recorrido desde cero

El script `scripts/fresh.sh` conserva el flujo solicitado por el usuario,
antes guardado como `fresh.sh` en el scratchpad temporal de Claude.

Desde `kryptopass-android`:

```bash
just fresh R5CW11Z9WVM
```

Recibe el serial ADB como argumento. Encuentra Desktop en el repositorio
hermano `../kryptopass-desktop`; no depende de rutas personales ni de `/tmp`.

El flujo guarda los logs de Android y Desktop anteriores y compila ambas
apps. Un fallo de compilación detiene el script antes del reset. Después
cierra Desktop, ejecuta su `just dev-reset`, desinstala Android para borrar
su perfil, instala el APK nuevo y abre ambas apps. Desktop conserva su
respaldo de datos y el llavero GnuPG. La vinculación y la identidad importada
del teléfono se preparan de nuevo durante el recorrido manual.

Los logs quedan en `${XDG_STATE_HOME:-$HOME/.local/state}/kryptopass-dev`:

- `fresh/FECHA-HORA-PID/`: logs anteriores, compilación y salida del reset,
  incluida la ubicación de su respaldo.
- `desktop-run.log`: Desktop de la ronda actual, incluidos mensajes QML.

El script anuncia el lanzamiento de `just run`; confirmar después en el log
que Desktop terminó de compilar y abrió su ventana. Su ejecución no sustituye
las comprobaciones manuales de desbloqueo, vinculación y Sync.

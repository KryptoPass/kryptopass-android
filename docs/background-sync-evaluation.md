# Evaluación futura: sincronización Android en segundo plano

Consulta del usuario, 2026-10-20. Diseño pendiente; no se incorpora un worker
ni un servicio en este hito de recuperación. Todavía falta implementar el
motor de sincronización y conectarlo a la bóveda real.

## Orden propuesto

1. Terminar recuperación de sesiones y comprobar desconexión humana persistente.
2. Implementar revisiones cifradas y firmadas, transacciones, conflictos,
   borrados persistentes e intercambio idempotente y reanudable.
3. Exponer una operación de sincronización acotada, independiente de Activity,
   Compose y de una conexión permanente. Reutilizarla desde UI y trabajo diferido.
4. Evaluar WorkManager con trabajo único por bóveda, restricciones de red,
   backoff, cancelación y límites por ejecución. Revalidar trust y la decisión
   persistente de desconexión antes de conectar y al confirmar escrituras.
5. Probar proceso terminado, reinicio, Doze, ahorro de batería Samsung, redes
   intermitentes y revocación/olvido mientras hay trabajo pendiente.

## Alcance y protección de claves

El worker intercambiaría objetos ya cifrados y metadatos mínimos del protocolo.
No debe descifrar credenciales, mantener desbloqueada la bóveda ni sortear la
biometría. La identidad del dispositivo también necesita una política explícita
de acceso mediante Keystore: si requiere autenticación local no disponible,
se pausa la operación; no se exporta a texto plano ni se relaja esa protección.
Olvidar/reset deben cancelar trabajo y evitar commits tardíos de generaciones
antiguas. Un QR o un resultado de descubrimiento no concede autorización.

WorkManager es adecuado para trabajo persistente y diferible, con ejecución
sujeta a restricciones del sistema. No garantiza un canal WebRTC siempre activo
ni una sincronización inmediata en cada cambio. Las tareas periódicas tienen
un intervalo mínimo de 15 minutos y su instante real puede retrasarse.
Si una transferencia iniciada por el usuario necesita continuar, evaluar la API
apropiada para esa transferencia; un worker largo puede requerir servicio en
primer plano y notificación, con las restricciones de la versión Android.

En P2P ambos peers deben estar alcanzables a la vez. El relay actual solo
transporta señalización; no almacena revisiones para entregar después. Un worker
no elimina esa condición ni convierte el relay en un buzón de sincronización.

Referencias oficiales:
- [WorkManager y trabajo persistente](https://developer.android.com/develop/background-work/background-tasks/persistent)
- [Definir trabajo y periodicidad](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work)
- [Workers de larga duración](https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/long-running)

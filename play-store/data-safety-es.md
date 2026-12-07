# Inventario preliminar para “Seguridad de los datos”

Google considera “recopilado” cualquier dato transmitido fuera del dispositivo, incluso si solo se procesa temporalmente. “Compartido” depende del rol contractual del tercero; confirmar los contratos y usos reales antes de declarar.

| Tipo de dato | ¿Se recopila? | Uso principal | Obligatorio/optional | Observaciones |
|---|---:|---|---|---|
| Nombre | Sí | Cuenta, pedidos y operación comercial | Cuenta: obligatorio | Firebase Auth/perfil; se incluye en pedidos. |
| Correo electrónico | Sí | Autenticación, seguridad y roles | Obligatorio | También se usa para asignaciones comerciales. |
| Número de teléfono | Sí | Verificación, contacto de entrega y negocio | Según flujo | Puede llegar al repartidor para completar la entrega. |
| ID de usuario | Sí | Autenticación, autorización y prevención de fraude | Obligatorio | UID de Firebase. |
| Dirección postal e instrucciones | Sí | Entrega de pedidos | Opcional hasta comprar | Incluye referencia e instrucciones escritas por el usuario. |
| Ubicación precisa | Sí | Elegir destino, cotizar ruta y seguimiento | Opcional | Permiso en primer plano; también se almacenan coordenadas de direcciones. |
| Historial de compras | Sí | Crear, mostrar y gestionar pedidos | Obligatorio al pedir | Productos, importes, estados y pago contra entrega. |
| Información de pago | Limitada | Registrar pago contra entrega | Obligatorio al pedir | No se capturan tarjetas ni cuentas bancarias; sí método, importe y estado. |
| Fotos | Sí | Imágenes de negocios y productos | Opcional, usuarios comerciales | Se cargan a Firebase Storage. |
| Otro contenido generado | Sí | Instrucciones, descripciones y evidencias operativas | Opcional/según rol | Evitar que usuarios escriban datos sensibles innecesarios. |
| Interacciones con la app | Sí, operativas | Funcionalidad, seguridad y auditoría | Obligatorio | Acciones de pedidos y gestión; no se detectó SDK de analítica publicitaria. |
| ID de dispositivo u otros ID | Sí | Notificaciones push y seguridad | Opcional | Token de Firebase Cloud Messaging e identificador de instalación. |
| Diagnósticos y fallos | No detectado | — | — | No se detectó Crashlytics. Confirmar infraestructura/logs de producción. |

## Finalidades que probablemente deben marcarse

- Funcionalidad de la app.
- Gestión de cuentas.
- Comunicaciones del desarrollador (notificaciones transaccionales).
- Prevención de fraude, seguridad y cumplimiento.

No marcar publicidad, marketing, personalización publicitaria ni analítica si la versión publicada sigue sin esos usos.

## Terceros/proveedores identificados

- Google Firebase: Authentication, Firestore, Storage, Cloud Functions y Cloud Messaging.
- Google Identity/servicios de inicio de sesión.
- OpenFreeMap/OpenStreetMap: mapas; el proveedor puede recibir IP y datos técnicos de las solicitudes.
- OpenRouteService/HeiGIT desde el backend: cálculo de rutas con coordenadas.
- Servicio de reparto integrado: recibe datos necesarios del cliente, comercio y pedido para realizar la entrega.

Determinar con el responsable legal si cada proveedor califica como “proveedor de servicios” bajo las excepciones de Google Play o si corresponde declararlo como dato compartido.

## Seguridad y eliminación

- Producción usa HTTPS y Firebase; declarar cifrado en tránsito: **Sí**.
- La app excluye sesiones, tokens y caché Firestore de copias de seguridad/transferencias.
- La app ofrece `Cuenta → Eliminar cuenta y datos`, que abre el recurso web público admitido por Google Play.
- La solicitud se inicia desde `https://chaski-food-9adba.web.app/delete-account/` y se procesa manualmente tras verificar la titularidad.
- El equipo debe acusar recibo en 7 días calendario y completar la solicitud en 30 días calendario; los registros mínimos restringidos indicados en la política pueden conservarse hasta 12 meses.

# Preparación para Google Play — Chaski Food

Este directorio reúne los recursos para completar Play Console y publicar la información legal mediante Firebase Hosting.

## Estado

- [x] AAB Release firmado (`versionCode 2`, `versionName 1.1.0-e6`).
- [x] Borrador de política de privacidad.
- [x] Borrador de página para solicitar eliminación de cuenta.
- [x] Textos de la ficha de Play Store.
- [x] Respuestas preliminares de los formularios de Play Console.
- [x] Icono y gráfico de funciones provisionales.
- [x] Configurar el correo público `chaskifood2@gmail.com`.
- [x] Preparar la ruta pública de solicitud de eliminación de cuenta.
- [x] Añadir dentro de la app el acceso a la solicitud de eliminación.
- [x] Implementar dentro de la app una ruta al recurso web, alternativa admitida por Google Play.
- [ ] Documentar y ejecutar cada solicitud manual verificada dentro de los plazos publicados.
- [ ] Crear una cuenta permanente para revisión y completar `access-instructions.md`.
- [ ] Capturar al menos dos pantallas reales de teléfono sin datos personales.
- [ ] Revisar la matriz de Seguridad de los datos con el responsable del proyecto.
- [ ] Publicar la política mediante Firebase Hosting, solo después de resolver los pendientes.

## Archivos

- `store-listing-es-419.md`: nombre y descripciones para la ficha.
- `play-console-answers.md`: respuestas sugeridas para los cuestionarios.
- `data-safety-es.md`: inventario preliminar para Seguridad de los datos.
- `access-instructions.md`: plantilla de acceso para revisores.
- `screenshots-plan.md`: pantallas que deben capturarse con datos de prueba.
- `hosting/public/`: política de privacidad y solicitud de eliminación.
- `assets/`: recursos gráficos provisionales.

## Validación antes de publicar

```bash
python3 play-store/validate_publishing.py
```

La validación debe terminar sin errores. Los textos son una preparación técnica y deben concordar con la operación real del servicio.

# Respuestas sugeridas para Play Console

Estas respuestas se basan en una auditoría del AAB y del código actual. Confirmarlas antes de guardar cada formulario.

## Política de privacidad

- URL: `https://chaski-food-9adba.web.app/privacy/`.
- Correo público: `chaskifood2@gmail.com`.

## Detalles de acceso

- ¿Todas las funciones están disponibles sin acceso especial?: **No**.
- Método: cuenta de prueba permanente, sin 2FA ni dependencia de SMS.
- Instrucciones: copiar la versión final de `access-instructions.md`.

## Anuncios

- ¿La app contiene anuncios?: **No**.
- La auditoría no encontró Google Mobile Ads, AdMob ni otro SDK publicitario.

## Clasificación de contenido

- Categoría: aplicación de compras/comida y servicios.
- Violencia, sexualidad, lenguaje ofensivo, juegos de azar y drogas: **No**, según las funciones actuales.
- Contenido generado por usuarios: **Sí, limitado/moderado**, porque usuarios comerciales pueden publicar nombres, descripciones e imágenes de negocios y productos.
- Compras digitales: **No**. Los pedidos son de bienes físicos y el método implementado es pago contra entrega.
- La respuesta final la calcula el cuestionario IARC; revisar que el catálogo real no ofrezca alcohol u otros productos regulados.

## Público objetivo

- Seleccionar únicamente: **18 años o más**.
- ¿Está dirigida a niños?: **No**.
- No usar imágenes ni lenguaje de marketing dirigido específicamente a menores.

## Seguridad de los datos

- Consultar `data-safety-es.md`.
- Datos cifrados en tránsito: **Sí** para producción (HTTPS/Firebase).
- Los usuarios pueden solicitar eliminación: **Sí** después de publicar y comprobar `https://chaski-food-9adba.web.app/delete-account/`.
- La ruta dentro de la app es `Cuenta → Eliminar cuenta y datos`; abre el recurso web, alternativa expresamente admitida por Google Play.
- Creación de cuenta: marcar **Nombre de usuario, contraseña y otros tipos de autenticación** y **OAuth**.

## Apps gubernamentales

- ¿Es una app gubernamental?: **No**.

## Funciones financieras

- ¿Ofrece funciones financieras reguladas?: **No**.
- Gestiona pedidos de comida con pago contra entrega; no ofrece crédito, banca, inversión, criptomonedas, transferencias ni billetera.

## Salud

- ¿Contiene funciones o datos de salud?: **No**.

## Categoría y contacto

- Aplicación / **Comida y bebida**.
- Correo público: `chaskifood2@gmail.com`.
- Nombre del desarrollador, dirección y teléfono: usar los datos legales de la cuenta de desarrollador.

## Ficha de Play Store

- Copiar textos desde `store-listing-es-419.md`.
- Icono: PNG de 512 × 512, máximo 1 MB.
- Gráfico de funciones: PNG/JPEG de 1024 × 500, máximo 15 MB.
- Capturas de teléfono: al menos 2 capturas reales, sin datos personales ni contenido de laboratorio engañoso.

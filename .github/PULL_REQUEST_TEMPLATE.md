## Resumen

<!-- Qué cambia y por qué. Enlaza el issue o el documento de diseño. -->

## Cómo se probó

<!--
Indica las recetas de just ejecutadas, los dispositivos usados y lo que no pudo
probarse. No afirmes que Keystore o biometría están validados por tests con
fakes JVM.
-->

## Seguridad

<!--
Describe cualquier cambio en confianza, criptografía, claves, red, Sync o
cadena de suministro. Si no aplica, dilo.
-->

## Lista de comprobación

- [ ] No incluye claves privadas, contraseñas, fixtures sintéticas, tokens ni
      datos personales.
- [ ] No regenera identidades ni confianza automáticamente.
- [ ] Usa bibliotecas estándar para criptografía y protocolos.
- [ ] Actualicé la documentación y `CHANGELOG.md` si el cambio es visible.
- [ ] Describí las limitaciones de prueba y la validación en hardware pendiente.
- [ ] Los cambios de seguridad, pairing, transporte o Sync tienen revisión
      independiente cuando corresponde.

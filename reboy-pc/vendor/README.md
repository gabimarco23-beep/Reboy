# Dépendances modifiées

`eframe` : copie d'eframe 0.38.1 (licence MIT ou Apache-2.0). Un seul changement, dans
`src/native/glow_integration.rs`, fonction `context_attributes_to_try` : la fenêtre demande OpenGL 4.6, 4.5, 4.3
puis 4.1 avant 3.3. Certains pilotes donnent exactement la version demandée, et la 3DS (4.3) comme la Wii U (4.5)
se croyaient alors sur une carte trop ancienne. À reporter lors d'une mise à jour d'egui.

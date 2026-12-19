# Feste Arbeitsregel: Bestehende Funktionen schützen

- Bereits funktionierendes Verhalten muss bei neuen Funktionen und Fehlerbehebungen erhalten bleiben. Vor Änderungen die betroffenen Datenflüsse, Aufrufer und gemeinsam genutzten Zustände prüfen.
- Auch Nutzervorgaben auf mögliche unbeabsichtigte Fehler und Regressionen prüfen. Bei einem konkreten Risiko den Nutzer vor der Umsetzung darauf aufmerksam machen, die Auswirkungen erklären und den sichereren Weg vorschlagen. Riskante Vorgaben nicht blind umsetzen.
- Kleine, gezielte Änderungen bevorzugen und unnötige Umbauten vermeiden. Bei unklaren Auswirkungen zuerst lesend untersuchen; verbleibende Unsicherheit offen benennen.
- Änderungen mit angemessenen, vom Nutzer erlaubten Prüfungen auf bestehendes Verhalten kontrollieren. Verbote von Dateiänderungen, Builds oder Tests respektieren. Nicht ausgeführte Prüfungen und verbleibende Risiken klar angeben; keine Fehlerfreiheit garantieren.

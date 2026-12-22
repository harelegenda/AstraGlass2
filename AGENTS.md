# Feste Arbeitsregel: Bestehende Funktionen schützen

- Bereits funktionierendes Verhalten muss bei neuen Funktionen und Fehlerbehebungen erhalten bleiben. Vor Änderungen die betroffenen Datenflüsse, Aufrufer und gemeinsam genutzten Zustände prüfen.
- Auch Nutzervorgaben auf mögliche unbeabsichtigte Fehler und Regressionen prüfen. Bei einem konkreten Risiko den Nutzer vor der Umsetzung darauf aufmerksam machen, die Auswirkungen erklären und den sichereren Weg vorschlagen. Riskante Vorgaben nicht blind umsetzen.
- Kleine, gezielte Änderungen bevorzugen und unnötige Umbauten vermeiden. Bei unklaren Auswirkungen zuerst lesend untersuchen; verbleibende Unsicherheit offen benennen.
- Änderungen mit angemessenen, vom Nutzer erlaubten Prüfungen auf bestehendes Verhalten kontrollieren. Verbote von Dateiänderungen, Builds oder Tests respektieren. Nicht ausgeführte Prüfungen und verbleibende Risiken klar angeben; keine Fehlerfreiheit garantieren.

# Feste Gestaltungsregel: Einfach, logisch und einheitlich

- UI-Änderungen vor der Umsetzung aus Nutzersicht prüfen: Jedes zusätzliche Element muss einen klaren Zweck erfüllen. Unnötige Dekoration, doppelte Informationen und unlogische Anordnungen vermeiden.
- Ein eindeutig erkennbares Logo nicht unmittelbar durch denselben Namen als zusätzliche Beschriftung wiederholen. Ergänzende Texte nur zeigen, wenn sie eine andere, hilfreiche Information vermitteln. Zugängliche Beschreibungen für Screenreader beibehalten.
- Vorhandene, bewährte Designmuster der App bevorzugen. Größen, Abstände, Schrift und Fokusdarstellung nicht ungefragt verändern; optische Anpassungen gezielt auf den gewünschten Bereich begrenzen.
- Fokus dezent und eindeutig darstellen. Bei Plattform-Postern nur den farbigen Rand hervorheben; Poster und Beschriftung beim Fokussieren weder vergrößern noch verkleinern oder in der Zeilenzahl verändern.
- Vor Abschluss die betroffenen Ansichten anhand des Codes auf redundante Beschriftungen und unbeabsichtigte Layout- oder Fokusänderungen prüfen. Visuelle Laufzeitprüfung nur durchführen, wenn sie erlaubt und verfügbar ist; nicht geprüfte Darstellung nicht als visuell bestätigt ausgeben.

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

# Verbindlicher Standard: Arbeitsablauf und Abschluss

Diese Regeln gelten dauerhaft für alle künftigen Aufgaben. Ausdrückliche aufgabenspezifische Nutzervorgaben, insbesondere Verbote von Dateiänderungen, Builds oder Tests, sind zu respektieren.

## 1. Zweistufiges Arbeiten

- Neue Aufgaben immer zuerst strikt lesend analysieren und einen konkreten Plan vorlegen.
- Dateiänderungen erst nach ausdrücklicher Freigabe durch den Nutzer durchführen. Die Freigabe muss die jeweilige Umsetzung abdecken.

## 2. Ganzheitliche Prüfung

- Zusammenhängende Bereiche immer gemeinsam prüfen: insbesondere Filme und Serien, alle Themes sowie D-Pad-Fokus und Back-Verhalten.
- Alle 14 App-Sprachen einschließlich `values-bs` in die Prüfung einbeziehen.
- Geplante Teilabdeckungen oder erkennbare Einschränkungen vor der Umsetzung melden. Nicht geprüfte Bereiche nicht als geprüft bestätigen.

## 3. UI- und Design-Disziplin

- Keine doppelten Beschriftungen neben Logos oder Icons; zugängliche Beschreibungen für Screenreader beibehalten.
- Bestehende Standard-Komponenten und Fokusrahmen verwenden.
- Keine ungefragten Effekte hinzufügen.
- Speicherschonend für ein Heap-Budget von ungefähr 138 MB arbeiten; insbesondere zusätzliche Bildpuffer, große Bilddekodierungen und parallele Vorladevorgänge begrenzen.

## 4. Pflicht-Abschluss nach Umsetzung

- Als abschließende ausführbare Prüfung ausschließlich `.\gradlew.bat compileDebugKotlin` ausführen. Kein `assembleDebug`, kein `assembleRelease`, keine Tests und keine sonstigen Build-Aufgaben ausführen.
- Ein ausdrückliches Build-Verbot für die aktuelle Aufgabe hat Vorrang; dann auch `compileDebugKotlin` nicht ausführen und dies knapp angeben.
- Keinen Quellcode und keine Diffs ausgeben.
- Den Abschluss knapp auf folgende Angaben begrenzen: (a) geänderte und neue Dateien, (b) tatsächlicher Stand der vollständigen Abdeckung der zusammenhängenden Bereiche einschließlich aller 14 Sprachen und `values-bs`, (c) Ergebnis von `compileDebugKotlin` beziehungsweise Hinweis auf dessen Nichtausführung.
- Vollständige Abdeckung nur bei tatsächlich durchgeführter Prüfung bestätigen; verbleibende Teilabdeckungen und Einschränkungen ausdrücklich benennen.

## 5. Git-Sicherheit

- Niemals eigenständig committen, taggen oder pushen; dafür ist eine ausdrückliche Nutzeranweisung erforderlich.
- Änderungen dürfen ausschließlich an `origin` (`harelegenda/AstraGlass2`) gehen, niemals an `upstream` (`imd-tv`). Auch mit Freigabe niemals zu `upstream` pushen.

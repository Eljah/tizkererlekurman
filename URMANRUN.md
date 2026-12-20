# UrmanRun: современный расчёт Лебяжьего

Исторические исходники, кадастровые полигоны и результаты остаются здесь без изменений. Актуальный источник расчёта и интерфейса перенесён в [Eljah/yomgaq](https://github.com/Eljah/yomgaq/tree/main/urmanrun), чтобы использовать именно его актуальный Java-граф WALK и не дублировать сетевой движок. [Код](https://github.com/Eljah/yomgaq/blob/main/src/main/java/org/yomgaq/urmanrun/LebyazhyeRun.java), [workflow](https://github.com/Eljah/yomgaq/actions/workflows/urmanrun-fresh.yml), [карта](https://eljah.github.io/yomgaq/UrmanRun/).

Начальный коммит интеграции: 2c6a94dcaa47dc0ce6cf3f8975c3c4ef983d0b36. Три варианта: now, old, none. Исходные 26 полигонов восстановлены из ранее опубликованного набора. Настройки новых расчётов следует вести в YOMGAQ; исходную реализацию здесь не удалять. Публикация происходит только после успешного расчёта и валидации.

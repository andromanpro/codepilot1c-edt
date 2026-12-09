# EDT Dark Factory

Dark Factory основана на [EDT Agent Bridge](https://github.com/Nspection/edt-agent-bridge/tree/87e8d5c154617ffc9f8f6869b1d321f1e6f91529) и включает изменения из [ветки нативных инструментов](https://github.com/Nspection/edt-agent-bridge/tree/0e9b252aa539bb0742e8ad071639d050880a3052). EDT Agent Bridge вырос из [CodePilot1C](https://github.com/ondysss/codepilot1c-edt). Происхождение адаптаций, авторство и лицензии указаны в [уведомлениях](THIRD_PARTY_NOTICES.md) и [лицензии](LICENSE).

Архитектор готовит постановку, ограничивает область правок и назначает проверки. Исполнитель работает внутри EDT или отдельным процессом. Если нужно уточнение, исполнитель возвращает вопрос и продолжает по согласованной постановке. Результат связывается с редакцией исходников и тестовой базой.

- [Подключение и установка](README.md)
- [Контекст задания](agent-bridge/WORKER-CONTEXT.md)
- [Доставка и проверка](agent-bridge/WORKER-DELIVERY.md)
- [Очередь Jira](agent-bridge/jira.md) и [очередь Блатеро](agent-bridge/blatero.md)
- [Релиз 1.4.0.20261208-workflow03](https://github.com/andromanpro/codepilot1c-edt/releases/tag/v1.4.0.20261208-workflow03)

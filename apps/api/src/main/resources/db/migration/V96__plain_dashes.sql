-- Texts HDInbox itself put in the database, without long dashes. Texts people wrote stay as they are.
UPDATE saved_replies SET body = replace(body, 'utrudnienia — poinformujemy', 'utrudnienia i poinformujemy')
WHERE body = E'Wiemy o problemie i **pracujemy nad jego usunięciem**. Przepraszamy za utrudnienia — poinformujemy, gdy wszystko wróci do normy.';

-- The line between the Polish and the English part of the out-of-office reply.
UPDATE ooo_config SET message_template = replace(message_template, E'\n\n—\n\n', E'\n\n---\n\n')
WHERE message_template LIKE E'%\n\n—\n\n%' AND length(message_template) <= 3996;

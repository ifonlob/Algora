-- Dos fichas sintéticas para probar filtros sin consultar el catálogo oficial.
INSERT INTO problem (id, title, discovered_at, catalog_topics) VALUES
  (212, 'Operación asfalto (fixture CI)', '2025-01-01T00:00:00Z',
   '{"categories":[{"id":1,"name":"Grafos"}],"concepts":["Grafos"],"estimate":{"level":4,"concepts":["Grafos"],"prerequisites":[],"reason":"Ficha sintética por categoría","confidence":"BAJA"}}'),
  (776, 'El timbalero (fixture CI)', '2025-01-01T00:00:00Z',
   '{"categories":[],"concepts":[],"statementEstimate":{"estimate":{"level":3,"concepts":["Intervalos"],"prerequisites":[],"reason":"Ficha sintética por enunciado","confidence":"BAJA"}}}');

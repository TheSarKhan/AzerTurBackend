-- Only international and domestic tours are offered. Tours already filed as excursions become one of the two, by country.
UPDATE tours t
   SET category_id = (SELECT id FROM service_categories WHERE code =
         CASE WHEN EXISTS (SELECT 1 FROM countries c WHERE c.id = t.country_id AND c.code <> 'AZ') THEN 'INTERNATIONAL_TOUR' ELSE 'DOMESTIC_TOUR' END)
 WHERE category_id = (SELECT id FROM service_categories WHERE code = 'EXCURSION');

DELETE FROM company_service_categories WHERE category_id = (SELECT id FROM service_categories WHERE code = 'EXCURSION');

-- kept, but switched off: older records may still point to it
UPDATE service_categories SET active = false WHERE code = 'EXCURSION';

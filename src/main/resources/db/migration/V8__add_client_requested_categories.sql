INSERT INTO categories(name, slug)
SELECT requested.name, requested.slug
FROM (VALUES
  ('Shampoo & conditioner', 'shampoo-conditioner'),
  ('Masks & pads', 'masks-pads'),
  ('Gift sets & kits', 'gift-sets-kits'),
  ('Shaving & beard', 'shaving-beard'),
  ('Make-up', 'make-up'),
  ('Eye care', 'eye-care'),
  ('Hair colour', 'hair-colour')
) AS requested(name, slug)
WHERE NOT EXISTS (
  SELECT 1
  FROM categories existing
  WHERE lower(existing.name) = lower(requested.name)
     OR existing.slug = requested.slug
);

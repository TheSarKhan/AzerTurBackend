CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE currencies (
  code        varchar(3) PRIMARY KEY,
  name        varchar(60) NOT NULL,
  symbol      varchar(8)  NOT NULL,
  rate_to_azn numeric(14,6) NOT NULL CHECK (rate_to_azn > 0),
  active      boolean NOT NULL DEFAULT true,
  updated_at  timestamptz NOT NULL DEFAULT now()
);
-- Reference rates for sorting and budget filters only; prices are always displayed in their own currency.
INSERT INTO currencies (code, name, symbol, rate_to_azn) VALUES
  ('AZN', 'Azərbaycan manatı', '₼', 1),
  ('USD', 'ABŞ dolları', '$', 1.70),
  ('EUR', 'Avro', '€', 1.98);

CREATE TABLE languages (
  code       varchar(5) PRIMARY KEY,
  name       varchar(40) NOT NULL,
  active     boolean NOT NULL DEFAULT false,
  is_default boolean NOT NULL DEFAULT false
);
INSERT INTO languages (code, name, active, is_default) VALUES
  ('az', 'Azərbaycanca', true, true), ('en', 'English', false, false), ('ru', 'Русский', false, false);

CREATE TABLE countries (
  id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  code       varchar(2) NOT NULL UNIQUE,
  slug       varchar(80) NOT NULL UNIQUE,
  name_az    varchar(100) NOT NULL,
  name_en    varchar(100) NOT NULL,
  name_ru    varchar(100) NOT NULL,
  active     boolean NOT NULL DEFAULT true,
  sort_order int NOT NULL DEFAULT 0
);

CREATE TABLE cities (
  id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  country_id uuid NOT NULL REFERENCES countries(id),
  slug       varchar(80) NOT NULL UNIQUE,
  name_az    varchar(100) NOT NULL,
  name_en    varchar(100) NOT NULL,
  name_ru    varchar(100) NOT NULL,
  latitude   numeric(9,6),
  longitude  numeric(9,6),
  popular    boolean NOT NULL DEFAULT false,
  active     boolean NOT NULL DEFAULT true,
  sort_order int NOT NULL DEFAULT 0
);
CREATE INDEX ix_cities_country ON cities(country_id);

CREATE TABLE service_categories (
  id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  code       varchar(40) NOT NULL UNIQUE,
  slug       varchar(60) NOT NULL UNIQUE,
  name_az    varchar(100) NOT NULL,
  name_en    varchar(100) NOT NULL,
  name_ru    varchar(100) NOT NULL,
  mode       varchar(10) NOT NULL CHECK (mode IN ('CATALOG','REQUEST')),
  active     boolean NOT NULL DEFAULT true,
  sort_order int NOT NULL DEFAULT 0
);

INSERT INTO service_categories (code, slug, name_az, name_en, name_ru, mode, sort_order) VALUES
  ('INTERNATIONAL_TOUR', 'xarici-turlar', 'Xarici turlar', 'International tours', 'Зарубежные туры', 'CATALOG', 1),
  ('DOMESTIC_TOUR', 'daxili-turlar', 'Daxili turlar', 'Domestic tours', 'Туры по Азербайджану', 'CATALOG', 2),
  ('EXCURSION', 'ekskursiyalar', 'Ekskursiyalar', 'Excursions', 'Экскурсии', 'CATALOG', 3),
  ('FLIGHT', 'aviabiletler', 'Aviabiletlər', 'Flights', 'Авиабилеты', 'REQUEST', 4),
  ('HOTEL', 'oteller', 'Otellər', 'Hotels', 'Отели', 'REQUEST', 5),
  ('VISA', 'viza', 'Viza', 'Visa', 'Виза', 'REQUEST', 6),
  ('INSURANCE', 'seyahet-sigortasi', 'Səyahət sığortası', 'Travel insurance', 'Страхование', 'REQUEST', 7),
  ('TRANSFER', 'transfer', 'Transfer', 'Transfer', 'Трансфер', 'REQUEST', 8),
  ('CAR_RENTAL', 'avtomobil-icaresi', 'Avtomobil icarəsi', 'Car rental', 'Аренда авто', 'REQUEST', 9),
  ('CUSTOM_TOUR', 'ferdi-turlar', 'Fərdi turlar', 'Custom tours', 'Индивидуальные туры', 'REQUEST', 10);

INSERT INTO countries (code, slug, name_az, name_en, name_ru, sort_order) VALUES
  ('AZ', 'azerbaycan', 'Azərbaycan', 'Azerbaijan', 'Азербайджан', 1),
  ('TR', 'turkiye', 'Türkiyə', 'Türkiye', 'Турция', 2),
  ('AE', 'birlesmis-ereb-emirlikleri', 'Birləşmiş Ərəb Əmirlikləri', 'United Arab Emirates', 'ОАЭ', 3),
  ('GE', 'gurcustan', 'Gürcüstan', 'Georgia', 'Грузия', 4),
  ('EG', 'misir', 'Misir', 'Egypt', 'Египет', 5);

INSERT INTO cities (country_id, slug, name_az, name_en, name_ru, latitude, longitude, popular, sort_order)
SELECT c.id, v.slug, v.az, v.en, v.ru, v.lat, v.lng, v.popular, v.ord
FROM (VALUES
  ('AZ','baki','Bakı','Baku','Баку',40.409264,49.867092,true,1),
  ('AZ','qebele','Qəbələ','Gabala','Габала',41.001500,47.845800,true,2),
  ('AZ','seki','Şəki','Sheki','Шеки',41.191900,47.170600,true,3),
  ('AZ','quba','Quba','Guba','Куба',41.361100,48.512800,true,4),
  ('AZ','qusar','Qusar','Gusar','Гусар',41.428100,48.436000,false,5),
  ('AZ','xinaliq','Xınalıq','Khinalug','Хиналуг',41.176900,48.127500,true,6),
  ('AZ','lenkeran','Lənkəran','Lankaran','Ленкорань',38.754200,48.851100,true,7),
  ('AZ','naxcivan','Naxçıvan','Nakhchivan','Нахичевань',39.209200,45.412200,true,8),
  ('AZ','gence','Gəncə','Ganja','Гянджа',40.682800,46.360600,false,9),
  ('AZ','samaxi','Şamaxı','Shamakhi','Шемаха',40.631400,48.641400,false,10),
  ('TR','istanbul','İstanbul','Istanbul','Стамбул',41.008200,28.978400,true,1),
  ('TR','antalya','Antalya','Antalya','Анталья',36.896900,30.713300,true,2),
  ('AE','dubay','Dubay','Dubai','Дубай',25.204800,55.270800,true,1),
  ('GE','tbilisi','Tbilisi','Tbilisi','Тбилиси',41.715100,44.827100,true,1),
  ('GE','batumi','Batumi','Batumi','Батуми',41.616700,41.636700,false,2),
  ('EG','sarm-el-seyx','Şarm əl-Şeyx','Sharm El Sheikh','Шарм-эль-Шейх',27.915800,34.329900,true,1),
  ('EG','hurqada','Hurqada','Hurghada','Хургада',27.257400,33.812900,false,2)
) AS v(cc, slug, az, en, ru, lat, lng, popular, ord)
JOIN countries c ON c.code = v.cc;

UPDATE countries SET slug = 'birlesmis-arab-emirlikleri' WHERE code = 'AE';

CREATE TABLE system_config (
  key         varchar(100) PRIMARY KEY,
  value       text NOT NULL,
  description varchar(300),
  updated_by  uuid,
  updated_at  timestamptz NOT NULL DEFAULT now()
);
INSERT INTO system_config (key, value, description) VALUES
  ('commission.default_percent', '15', 'Standart komissiya faizi'),
  ('booking.default_hold_hours', '24', 'Rezervasiya üçün standart saxlama müddəti (saat)'),
  ('commission.settlement_due_days', '10', 'Hesablaşma ödənişi üçün müddət (gün)'),
  ('travel_request.max_companies', '10', 'Bir sorğuya təyin olunan maksimum şirkət sayı'),
  ('travel_request.expiry_days', '14', 'Səyahət sorğusunun etibarlılıq müddəti (gün)'),
  ('quotation.default_validity_days', '7', 'Təklifin standart etibarlılıq müddəti (gün)'),
  ('booking.infants_take_seat', 'false', 'Körpələr yer tutur');

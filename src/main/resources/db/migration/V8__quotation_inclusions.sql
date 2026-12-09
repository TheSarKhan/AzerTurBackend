-- What an option includes (hotel, breakfast, transfer ...), one entry per line, shown as a checklist in the PDF and on the offer page.
ALTER TABLE quotation_options ADD COLUMN inclusions text;

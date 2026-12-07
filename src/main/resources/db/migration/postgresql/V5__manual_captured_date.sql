-- Capture date the user entered for a photo without an EXIF date (year/month/day only).
alter table image_assets add column manual_captured_date date;

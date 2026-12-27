-- Room names, floor labels and notes are shown beside each other in lists and
-- in the change-room picker: a long one breaks the layout. New rows are held
-- to the limits; rows written before this keep their text (NOT VALID).
ALTER TABLE rooms
    ADD CONSTRAINT rooms_room_number_length CHECK (char_length(room_number) <= 10) NOT VALID,
    ADD CONSTRAINT rooms_floor_label_length CHECK (floor_label IS NULL OR char_length(floor_label) <= 20) NOT VALID,
    ADD CONSTRAINT rooms_note_length CHECK (note IS NULL OR char_length(note) <= 20) NOT VALID;

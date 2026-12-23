# Jeu de test RPG Maker XP, libre, écrit pour ReBoy.
# Carré blanc : la sauvegarde d'avant est relue. Bande verte : valider. Bande bleue : écrire « a » après la touche A de RPG Maker.
# Annuler : quitter. Le fond n'est rouge que si l'écriture de Ruby 1.8, celle de RPG Maker XP, est comprise.
class String
  alias getbyte []
  alias bytesize size
end
def ruby_18?
  tours = 0
  loop do
    tours += 1
    retry if tours < 2
    break
  end
  return "GIF"[0] == 0x47 && "abc"[0] == ?a && "abc"[1, 1] == "b" && "é".bytesize == 2 && "é" !~ /[\x80-\x9f]/
end
#--- script suivant
def mot(t)
  return t[/<([a-z][0])>/] ? $~.pre_match + $1 : "" if t[0] == 0x61
end
$sortie = proc { |x| return x + 1 if x }
def fond(n)
  case n
  when 0: return Color.new(230, 20, 20)
  when "a:b", 2: Color.new(20, 20, 20)
  end
end
saved = File.exist?("Save1.rxdata")
s = Sprite.new
s.bitmap = Bitmap.new(640, 480)
s.bitmap.fill_rect(0, 0, 640, 480, fond(ruby_18? && mot("a<b0>") == "ab0" && $sortie.call(1) == 2 && choix([299, 1]) == 300 ? [1, nil].nitems - 1 : 2))
s.bitmap.fill_rect(10, 10, 40, 40, Color.new(255, 255, 255)) if saved
File.open("Save1.rxdata", "wb") { |f| Marshal.dump([1, 2, 3], f) }
loop do
  Graphics.update
  Input.update
  s.bitmap.fill_rect(0, 400, 640, 40, Color.new(20, 220, 20)) if Input.trigger?(Input::C)
  Input.text_input = true if Input.trigger?(Input::A)
  if Input.text_input && Input.gets.include?("a")
    s.bitmap.fill_rect(0, 440, 640, 40, Color.new(20, 20, 230))
    Input.text_input = false
  end
  break if Input.trigger?(Input::B)
end

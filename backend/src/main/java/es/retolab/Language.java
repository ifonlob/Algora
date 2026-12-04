package es.retolab;

enum Language {
    JAVA("Java", "solution.java"),
    C("C", "solution.c"),
    CPP("C++", "solution.cpp");

    final String label;
    final String file;

    Language(String label, String file) {
        this.label = label;
        this.file = file;
    }

    static Language orJava(Language language) {
        return language == null ? JAVA : language;
    }
}

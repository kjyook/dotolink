package com.pinpop.placeresolution.concurrencystudy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Explicit default-off writer for the source-free supplemental timing receipt. */
public final class ProductionCompositionTimingReceiptCli {

	private ProductionCompositionTimingReceiptCli() {
	}

	public static void main(String[] args) throws IOException {
		if (args.length != 1) {
			throw new IllegalArgumentException("expected timing receipt output path");
		}
		Path output = Path.of(args[0]).toAbsolutePath().normalize();
		Files.createDirectories(output.getParent());
		Files.write(output, ProductionCompositionTimingReceipt.measure());
	}
}

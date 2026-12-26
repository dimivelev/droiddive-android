package dev.droiddive.android.evals;

import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class ReefShopActivity extends ReefActivity {
    @Override
    void home() throws JSONException {
        page("Shop", null);
        button("Cart (" + list("cart").length() + ")", this::showCart);
        for (int i = 0; i < list("products").length(); i++) {
            JSONObject product = list("products").getJSONObject(i);
            button(product.getString("name"), () -> showProduct(product));
        }
    }

    private void showProduct(JSONObject product) throws JSONException {
        page(product.getString("name"), this::home);
        label("Price: " + product.getInt("price") + " EUR");
        if (!product.getBoolean("stock")) {
            label("Sold out");
            return;
        }
        RadioGroup colors = new RadioGroup(this);
        JSONArray names = product.getJSONArray("colors");
        for (int i = 0; i < names.length(); i++) {
            RadioButton color = new RadioButton(this);
            color.setText(names.getString(i));
            color.setId(i + 1);
            colors.addView(color);
        }
        colors.check(1);
        label("Color");
        add(colors);
        int[] count = {1};
        TextView quantity = label("Quantity: 1");
        button("One more", () -> quantity.setText("Quantity: " + ++count[0]));
        button("One less", () -> quantity.setText("Quantity: " + (count[0] = Math.max(1, count[0] - 1))));
        button("Add to cart", () -> {
            list("cart").put(
                new JSONObject()
                    .put("item", product.getString("name"))
                    .put("color", names.getString(colors.getCheckedRadioButtonId() - 1))
                    .put("quantity", count[0]));
            save();
            showCart();
        });
    }

    private void showCart() throws JSONException {
        page("Your cart", this::home);
        JSONArray cart = list("cart");
        for (int i = 0; i < cart.length(); i++) {
            int index = i;
            JSONObject line = cart.getJSONObject(i);
            label(line.getInt("quantity") + " x " + line.getString("item") + ", " + line.getString("color"));
            button("Take out " + line.getString("item"), () -> {
                cart.remove(index);
                save();
                showCart();
            });
        }
        if (cart.length() == 0) {
            label("The cart is empty");
            return;
        }
        button("Place order", () -> {
            list("orders").put(new JSONArray(cart.toString()));
            while (cart.length() > 0) cart.remove(0);
            save();
            page("Thank you", this::home);
            label("Your order was placed");
        });
    }
}
